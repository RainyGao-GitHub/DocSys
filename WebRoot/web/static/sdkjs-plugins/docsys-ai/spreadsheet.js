/* Trusted cell and bounded-range operations for OnlyOffice 7.0.1 build 37. */
// Invoke with plugin.info.interface=true and callCommand(command, false, false).
// Mutations own the asynchronous collaboration lock and history transaction.
window.docsysAI = window.docsysAI || {};
window.docsysAI.spreadsheetCommand = function () {
    var response = { type: 'docsys-ai-result', id: Asc.scope.requestId };
    function send() {
        var frames = window.document.querySelectorAll('iframe');
        for (var i = 0; i < frames.length; i++) {
            if (frames[i].src.includes('/sdkjs-plugins/docsys-ai/')) frames[i].contentWindow.postMessage(response, window.location.origin);
        }
    }
    function fail(code) { throw new Error(code); }
    try {
        var request = JSON.parse(decodeURIComponent(Asc.scope.request));
        var sdk = window.AscCommonExcel;
        // Preserve SDK objects (including theme colors, borders and rich text) for cell comparison and failed-write recovery.
        var classes = ['s0', 'an', 'vb', 'lOc', 'ekd', 'rsb', 'FV', 'hp', 'Sh', 'jf', 'TT', 'qq', 'Srb', 'Y2b', 'ora'];
        var borderStyles = ['none', 'double', 'hair', 'dashDotDot', 'dashDot', 'dotted', 'dashed', 'thin', 'mediumDashDotDot', 'slantDashDot', 'mediumDashDot', 'mediumDashed', 'medium', 'thick'];
        var borderSides = { top: 't', right: 'r', bottom: 'b', left: 'qe' };
        var underlines = ['double', 'doubleAccounting', 'none', 'single', 'singleAccounting'];
        var scripts = ['baseline', 'superscript', 'subscript'];
        var formatSetters = {
            bold:'SetBold', italic:'SetItalic', size:'SetFontSize', numberFormat:'SetNumberFormat',
            alignment:'SetAlignHorizontal', wrapText:'SetWrapText', verticalAlignment:'SetAlignVertical', font:'SetFontName',
            color:function (raw, value) { raw.$qa(color(value)); }, fill:function (raw, value) { raw.setFillColor(color(value)); },
            underline:function (raw, value) { raw.AX(underlines.indexOf(value)); }, strike:function (raw, value) { raw.H2(value); },
            vertical:function (raw, value) { raw.Jua(scripts.indexOf(value)); }, indent:function (raw, value) { raw.hda(value); },
            textRotation:function (raw, value) { raw.G2(value > 90 && value !== 255 ? 90 - value : value); },
            shrinkToFit:function (raw, value) { raw.nha(value); }, locked:function (raw, value) { raw.Kga(value); },
            borders:function (raw, value) {
                var border = raw.b0(raw.Gb.ya, raw.Gb.za).clone();
                Object.keys(value).forEach(function (side) {
                    var edge = value[side], native = new sdk.FV();
                    native.Pk(borderStyles.indexOf(edge.style));
                    if (edge.color) native.c = color(edge.color);
                    border[borderSides[side]] = native;
                });
                // Range.SetBorders would clear the neighboring cell's opposite edge.
                raw.Hb.Z0(raw.Gb.ya, raw.Gb.za, function (cell) { cell.KL(border); });
            },
        };
        var formatKeys = Object.keys(formatSetters).concat('richText');
        function pack(value) {
            if (value == null || typeof value !== 'object') return value;
            if (Array.isArray(value)) return value.map(pack);
            var type = classes.find(function (name) { return Object.getPrototypeOf(value) === sdk[name].prototype; });
            if (!type && Object.getPrototypeOf(value) !== Object.prototype) fail('UNSUPPORTED_CELL_FORMAT');
            var fields = {};
            Object.keys(value).sort().forEach(function (key) {
                if (!['Wl', 'dx', 'Rdd'].includes(key) && value[key] !== undefined && typeof value[key] !== 'function') fields[key] = pack(value[key]);
            });
            return { type: type || null, fields: fields };
        }
        function unpack(value) {
            if (value == null || typeof value !== 'object') return value;
            if (Array.isArray(value)) return value.map(unpack);
            var result = value.type ? new sdk[value.type]() : {};
            Object.keys(value.fields).forEach(function (key) { result[key] = unpack(value.fields[key]); });
            return result;
        }
        function sheet(selector, id) {
            var target;
            if (id !== undefined) {
                if (typeof id !== 'string' || !id) fail('INVALID_SHEET_ID');
                target = Api.GetSheets().find(function (item) { return String(item.Hb.Cd()) === id; });
                if (target && selector !== undefined && selector !== target.GetName()) fail('SHEET_MISMATCH');
            } else if (selector === undefined) target = Api.GetActiveSheet();
            else if (typeof selector === 'string') target = Api.GetSheet(selector);
            if (!target) fail('SHEET_NOT_FOUND');
            return target;
        }
        function identity(target) { return { name: target.GetName(), id: String(target.Hb.Cd()) }; }
        function sheetProperties(target) {
            var model = target.Hb, tab = model.kv && model.kv.fea;
            return { hidden: model.tga === 2 ? 'veryHidden' : model.FD(), tabColor: hex(tab), tabColorSource: colorSource(tab) };
        }
        function sheetEntry(target) {
            var entry = Object.assign(identity(target), { index: target.GetIndex() }, sheetProperties(target));
            entry.expected = sheetStateExpected(target, 'sheet', [target.GetName(), sheetProperties(target), structureExpected(target), copiedSheetPrint(target), copiedSheetObjects(target)]);
            entry.propertiesExpected = sheetStateExpected(target, 'sheetProperties', sheetProperties(target));
            return entry;
        }
        function range(target, address, single) {
            if (typeof address !== 'string' || !(single ? /^[$]?[A-Z]{1,3}[$]?[1-9][0-9]*$/i : /^[$]?[A-Z]{1,3}[$]?[1-9][0-9]*(:[$]?[A-Z]{1,3}[$]?[1-9][0-9]*)?$/i).test(address)) fail('INVALID_RANGE');
            var found = target.GetRange(address);
            if (!found || !found.Zh) fail('INVALID_RANGE');
            var b = found.Zh.Gb;
            if (b.ya < 0 || b.za < 0 || b.Wa > 1048575 || b.Za > 16383) fail('INVALID_RANGE');
            return found;
        }
        function a1(row, col) {
            var letters = '';
            for (col++; col > 0; col = Math.floor((col - 1) / 26)) letters = String.fromCharCode(65 + (col - 1) % 26) + letters;
            return letters + (row + 1);
        }
        function addressOf(b) {
            var first = a1(b.ya, b.za), last = a1(b.Wa, b.Za);
            return first === last ? first : first + ':' + last;
        }
        function instanceOf(target) {
            // The SDK regenerates sheet IDs when loading an XLSX. Even an equal
            // runtime ID may refer to another sheet in a newly opened workbook.
            var instances = window.docsysSpreadsheetInstances || (window.docsysSpreadsheetInstances = new WeakMap());
            if (!instances.has(target.Hb)) instances.set(target.Hb, Array.from(window.crypto.getRandomValues(new Uint32Array(4))).join('-'));
            return instances.get(target.Hb);
        }
        function anchorFor(target, ranges, receipt) {
            var id = identity(target);
            var anchor = { kind: 'spreadsheet-range-v1', sheetId: id.id, sheetName: id.name, sheetInstance: instanceOf(target), ranges: ranges,
                proof: anchorProof(target, ranges.map(function (address) { return range(target, address, false).Zh; }), receipt) };
            if (receipt) anchor.receipt = true;
            return anchor;
        }
        function resolveAnchor(anchor) {
            if (!anchor || anchor.kind !== 'spreadsheet-range-v1' || typeof anchor.sheetId !== 'string'
                    || typeof anchor.sheetName !== 'string' || typeof anchor.sheetInstance !== 'string'
                    || !Array.isArray(anchor.ranges) || !anchor.ranges.length || anchor.ranges.length > 64
                    || (anchor.receipt !== undefined && anchor.receipt !== true)
                    || (anchor.proof !== null && !/^xlsx-anchor-v1:[0-9a-f]{64}$/.test(anchor.proof))) fail('INVALID_ANCHOR');
            var sheets = Api.GetSheets(), names = sheets.filter(function (item) { return item.GetName() === anchor.sheetName; });
            if (names.length !== 1 || names[0].Hb.FD()) fail('ANCHOR_EXPIRED');
            // A renamed local sheet is stale, even if another sheet takes its name.
            if (sheets.some(function (item) { return item.Hb !== names[0].Hb && instanceOf(item) === anchor.sheetInstance; })) fail('ANCHOR_EXPIRED');
            var target = names[0], local = instanceOf(target) === anchor.sheetInstance;
            if (local && identity(target).id !== anchor.sheetId) fail('ANCHOR_EXPIRED');
            var ranges = Array.from(new Set(anchor.ranges)).map(function (address) {
                var selected;
                try { selected = range(target, address, false); } catch (error) { fail('INVALID_ANCHOR'); }
                if (selected.Zh.Hb !== target.Hb || addressOf(selected.Zh.Gb) !== address) fail('INVALID_ANCHOR');
                return selected.Zh;
            });
            var key = JSON.stringify([anchor.sheetInstance, anchor.sheetId, anchor.sheetName, ranges.map(function (raw) { return addressOf(raw.Gb); }), anchor.proof]);
            var accepted = request.action === 'exec' && window.docsysSpreadsheetScopes && window.docsysSpreadsheetScopes.get(target.Hb);
            var proof = accepted && accepted.has(key) ? accepted.get(key) : anchor.proof;
            if (proof !== null ? anchorProof(target, ranges, anchor.receipt) !== proof : !local || !!(accepted && accepted.has(key))) fail('ANCHOR_EXPIRED');
            return { target: target, ranges: ranges, key: key };
        }
        function clip(value, limit) {
            var s = String(value);
            if (s.length <= limit) return s;
            var last = s.charCodeAt(limit - 1);
            return s.slice(0, last >= 0xd800 && last <= 0xdbff ? limit - 1 : limit) + '…（已截断）';
        }
        function activeView() { return Api.zc && Api.zc.Qf(); }
        function readSelection() {
            var target = Api.GetActiveSheet(), view = activeView();
            if (!target || !target.Hb) fail('NO_SELECTION');
            if (!view || view.model !== target.Hb || Api.zc.y2() || Api.zc.hgd || view.xhb || view.Yg.bNa()) fail('UNSUPPORTED_SELECTION');
            // GetSelection() drops all but the last area of a Ctrl-selection.
            var active = target.Hb.Fj, areas = active && active.Lf;
            if (!areas || !areas.length || areas.every(function (b) {
                return b.ya === b.Wa && b.za === b.Za && b.ya === areas[0].ya && b.za === areas[0].za;
            })) fail('NO_SELECTION');
            if (areas.length > 64) fail('UNSUPPORTED_SELECTION');
            if (Api.GetSheets().filter(function (item) { return item.GetName() === target.GetName(); }).length !== 1) fail('UNSUPPORTED_SELECTION');
            var ranges = [], preview = [], total = 0, visited = new Set();
            areas.forEach(function (b) {
                var address = addressOf(b);
                if (ranges.includes(address)) return;
                ranges.push(address);
                total += (b.Wa - b.ya + 1) * (b.Za - b.za + 1);
                for (var row = b.ya; row <= b.Wa && preview.length < 8; row++) for (var col = b.za; col <= b.Za && preview.length < 8; col++) {
                    var key = a1(row, col);
                    if (visited.has(key)) continue;
                    visited.add(key);
                    var cell = target.GetRangeByNumber(row, col), text = cell.GetText();
                    preview.push(key + '：' + (text === '' ? '（空白）' : clip(text, 80)));
                }
            });
            if (total > preview.length && areas.some(function (b) {
                for (var row = b.ya; row <= b.Wa; row++) for (var col = b.za; col <= b.Za; col++) if (!visited.has(a1(row, col))) return true;
                return false;
            })) preview.push('…（预览已截断）');
            var anchor = anchorFor(target, ranges);
            return { label: clip('工作表「' + anchor.sheetName + '」 ' + ranges.join('、'), 280), preview: preview.join(String.fromCharCode(10)), anchor: anchor };
        }
        function locate(anchor) {
            var resolved = resolveAnchor(anchor), target = resolved.target;
            // Switching sheets can commit an open cell editor. Leave it alone.
            if (!activeView() || Api.zc.y2() || Api.zc.hgd) fail('CONFLICT_OR_BUSY');
            if (resolved.ranges.some(function (raw) { return !target.Hb.hUg(raw.Gb).isEqual(raw.Gb); })) fail('ANCHOR_EXPIRED');
            Api.asc_showWorksheet(target.GetIndex());
            var view = activeView();
            if (!view || view.model !== target.Hb || Api.GetActiveSheet().Hb !== target.Hb) fail('ANCHOR_EXPIRED');
            // Same view path as the name box, using all rectangles at once.
            Api.zc.mch(resolved.ranges);
            if (JSON.stringify(target.Hb.Fj.Lf.map(addressOf)) !== JSON.stringify(resolved.ranges.map(function (raw) { return addressOf(raw.Gb); }))) fail('ANCHOR_EXPIRED');
            return { located: true };
        }
        function sameState(left, right) { return JSON.stringify(canonical(left)) === JSON.stringify(canonical(right)); }
        function canonical(value) {
            if (value == null || typeof value !== 'object') return value;
            if (Array.isArray(value)) return value.map(canonical);
            var result = {};
            Object.keys(value).sort().forEach(function (key) { result[key] = canonical(value[key]); });
            return result;
        }
        function signature(state) {
            var content = state.content && state.content.formula ? { formula: state.content.formula, array: state.content.array } : state.content;
            var input = JSON.stringify(canonical([state.sheet.id, state.sheet.name, state.address, content, state.style, state.effective, state.hyperlink]));
            // Synchronous SHA-256 keeps expected compact inside the serialized SDK command.
            var bytes = new window.TextEncoder().encode(input), words = [], length = bytes.length;
            for (var i = 0; i < length; i++) words[i >> 2] = (words[i >> 2] || 0) | bytes[i] << (24 - i % 4 * 8);
            words[length >> 2] = (words[length >> 2] || 0) | 128 << (24 - length % 4 * 8);
            var blocks = Math.ceil((length + 9) / 64) * 16;
            words[blocks - 2] = Math.floor(length / 536870912); words[blocks - 1] = length * 8;
            var hash = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19];
            var k = [0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
            function rotate(n, bits) { return n >>> bits | n << (32 - bits); }
            for (var block = 0; block < blocks; block += 16) {
                var w = [], h = hash.slice();
                for (var j = 0; j < 64; j++) {
                    if (j < 16) w[j] = words[block + j] | 0;
                    else {
                        var x = w[j - 15], y = w[j - 2];
                        w[j] = (w[j - 16] + (rotate(x, 7) ^ rotate(x, 18) ^ x >>> 3) + w[j - 7] + (rotate(y, 17) ^ rotate(y, 19) ^ y >>> 10)) | 0;
                    }
                    var t = (h[7] + (rotate(h[4], 6) ^ rotate(h[4], 11) ^ rotate(h[4], 25)) + (h[4] & h[5] ^ ~h[4] & h[6]) + k[j] + w[j]) | 0;
                    var u = ((rotate(h[0], 2) ^ rotate(h[0], 13) ^ rotate(h[0], 22)) + (h[0] & h[1] ^ h[0] & h[2] ^ h[1] & h[2])) | 0;
                    h = [(t + u) | 0, h[0], h[1], h[2], (h[3] + t) | 0, h[4], h[5], h[6]];
                }
                hash = hash.map(function (n, index) { return (n + h[index]) | 0; });
            }
            return 'xlsx-v1:' + hash.map(function (n) { return ('00000000' + (n >>> 0).toString(16)).slice(-8); }).join('');
        }
        function typedContent(content) {
            if (!content) return null;
            if (content.Ll) return ['formula', content.Ll];
            var v = content.value, types = window.AscCommon.eP;
            if (v.type === types.String) return ['string', v.text == null ? (v.vn || []).map(function (part) { return part.text; }).join('') : v.text];
            if (v.Hd == null && v.text == null && v.vn == null) return null;
            if (v.type === types.uha) return ['boolean', v.Hd === 1];
            return [v.type === types.Error ? 'error' : 'number', v.Hd == null ? v.text : v.Hd];
        }
        function anchorProof(target, ranges, receipt) {
            // Use materialized content and formulas, not session caches or style object IDs.
            // Include neighboring record labels to distinguish structurally shifted rows.
            var data = [], seen = new Set(), witnessed = false, bytes = 0;
            for (var i = 0; i < ranges.length; i++) {
                var b = ranges[i].Gb, firstRow = receipt ? b.ya : Math.max(0, b.ya - 1),
                    lastRow = receipt ? b.Wa : Math.min(1048575, b.Wa + 1), firstCol = Math.max(0, b.za - 1), lastCol = Math.min(16383, b.Za + 1);
                if ((lastRow - firstRow + 1) * (lastCol - firstCol + 1) > 2048) return null;
                for (var row = firstRow; row <= lastRow; row++) for (var col = firstCol; col <= lastCol; col++) {
                    var address = a1(row, col);
                    if (seen.has(address)) continue;
                    seen.add(address);
                    if (seen.size > 2048) return null;
                    var value = typedContent(target.GetRangeByNumber(row, col).Zh.CR());
                    if (value === null) continue;
                    witnessed = true;
                    bytes += JSON.stringify(value).length;
                    if (bytes > 256 * 1024) return null;
                    data.push([address, value]);
                }
            }
            if (!witnessed) return null;
            var name = target.GetName();
            return signature({ sheet: { id: name, name: name }, address: ranges.map(function (raw) { return addressOf(raw.Gb); }).join(','),
                content: data }).replace('xlsx-v1:', 'xlsx-anchor-v1:');
        }
        function snapshot(target, cell) {
            var raw = cell.Zh, content = raw.CR(), direct = null;
            if (content && !content.Ll && content.value.Hd == null && content.value.text == null && content.value.vn == null) content = null;
            raw.Hb.du(raw.Gb.ya, raw.Gb.za, function (value) { if (value) direct = value.Rd; });
            var merged = raw.uCa();
            return { sheet: identity(target), address: cell.GetAddress(false, false, 'xlA1'),
                content: content ? { formula: content.Ll || null, value: pack(content.value), array: content.V4b ? addressOf(content.V4b) : null } : null,
                style: pack(direct), effective: pack(raw.Owd()), hyperlink: hyperlinkState(raw), mergedRange: merged ? merged.Tla() : null };
        }
        function cellExpected(state) {
            return canonicalCellSignature(state, state.mergedRange);
        }
        function rangeSignature(target, selected, states) {
            var proofs = states.map(cellExpected), address = addressOf(selected.Zh.Gb);
            var notes = sortNotes(target, selected.Zh.Gb);
            var value = signature({ sheet: { id:'range' }, address:'range', content: [proofs,notes] });
            var reads = window.docsysRangeReads || (window.docsysRangeReads = new WeakMap());
            if (!reads.has(target.Hb)) reads.set(target.Hb, new Map());
            var entries = reads.get(target.Hb);
            if (!entries.has(value) && entries.size >= 64) entries.delete(entries.keys().next().value);
            var b = selected.Zh.Gb, prior = entries.get(value) || [];
            if (!prior.some(function (entry) {
                var bounds = entry.bounds;
                return bounds.ya === b.ya && bounds.za === b.za && bounds.Wa === b.Wa && bounds.Za === b.Za;
            })) prior.push({ bounds:{ ya:b.ya, za:b.za, Wa:b.Wa, Za:b.Za }, proofs:proofs, notes:notes });
            prior.forEach(function (entry) { entry.states = entry.states || []; });
            var current = prior.find(function (entry) {
                return entry.bounds.ya === b.ya && entry.bounds.za === b.za && entry.bounds.Wa === b.Wa && entry.bounds.Za === b.Za;
            });
            if (current) current.states = states;
            entries.set(value, prior);
            return value;
        }
        function changedCellFields(changes, address) {
            var fields = new Set();
            changes.forEach(function (patch) {
                if (patch.kind !== 'spreadsheet-cell-v1' || patch.before.address !== address || patch.after.address !== address) return;
                ['content', 'style', 'hyperlink'].forEach(function (field) {
                    if (!sameState(patch.before[field], patch.after[field])) fields.add(field);
                });
            });
            return fields;
        }
        function cellStateMatches(actual, prior, ignored) {
            return ['content', 'style', 'hyperlink', 'mergedRange'].every(function (field) {
                return ignored.has(field) || sameState(actual[field], prior[field]);
            });
        }
        function rangeMatches(target, selected, states, expected, includeNotes, changes) {
            var reads = window.docsysRangeReads, entries = reads && reads.get(target.Hb), candidates = entries && entries.get(expected);
            if (!candidates) return false;
            var edited = selected.Zh.Gb, editWidth = edited.Za - edited.za + 1;
            return candidates.some(function (prior) {
                var b = prior.bounds, width = b.Za - b.za + 1;
                if (edited.ya < b.ya || edited.za < b.za || edited.Wa > b.Wa || edited.Za > b.Za) return false;
                if (includeNotes && JSON.stringify(sortNotes(target,edited)) !== JSON.stringify(prior.notes.filter(function (entry) {
                    return edited.contains(columnIndex(entry[0].replace(/[0-9]+$/,'')),rowNumber(entry[0]));
                }))) return false;
                return states.every(function (state, index) {
                    var row = edited.ya + Math.floor(index / editWidth), col = edited.za + index % editWidth;
                    var priorState = prior.states && prior.states[(row - b.ya) * width + col - b.za];
                    return priorState ? cellStateMatches(state, priorState, changedCellFields(changes || [], state.address))
                        : cellExpected(state) === prior.proofs[(row - b.ya) * width + col - b.za];
                });
            });
        }
        function rowBand(target, first, last) {
            var cells = {}, rows = {}, model = target.Hb;
            visitRangeCells(model, new window.Asc.Range(0, first, 16383, last), function (raw) {
                var state = snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd));
                if (state.content || state.style || state.hyperlink) cells[state.address] = state;
            });
            model.EUc(function (raw) {
                if (raw.index < first || raw.index > last) return;
                var state = dimensionSnapshot(target, 'row', raw.index);
                state.style = pack(raw.Rd);
                var empty = { sheet:state.sheet, axis:'row', index:raw.index, props:new sdk.rPe(), autoHeight:false };
                if (state.style || structuralRowSignature(state) !== structuralRowSignature(empty)) rows[raw.index] = state;
            });
            return { cells:cells, rows:rows };
        }
        function structuralNames() {
            var names = [];
            Api.fk.Dh.Qcb(function (name) {
                var native = name.eyb();
                if (native.asc_getType() === window.Asc.vga.table || native.asc_getIsXlnm()) return;
                names.push({ name:native.asc_getName(), scope:name.gH == null ? null : Api.fk.lF(name.gH).Si(), reference:name.Oh });
            });
            return names.sort(function (a, b) { return nameKey(a).localeCompare(nameKey(b)); });
        }
        function guardBand(target, axis, start, end, insert) {
            var model = target.Hb, rows = axis === 'row', first = rows ? 'ya' : 'za', last = rows ? 'Wa' : 'Za';
            var band = rows ? new window.Asc.Range(0, start, 16383, end) : new window.Asc.Range(start, 0, end, 1048575);
            if (visitRangeCells(model, wholeSheet(), function (raw) {
                var array = raw.$K() && raw.tq.Oh;
                return array && (insert ? array[first] < start && start <= array[last] : array.Lt(band)) ? true : undefined;
            })) fail('ROW_STRUCTURE_ARRAY');
            Api.GetSheets().forEach(function (owner) {
                owner.Hb.Xo.forEach(function (pivot) {
                    var output = pivot.gw(), parser = window.Asc.nNa.prototype;
                    // Parsing a pivot source can register a history object even during a read.
                    var source = AscFormat.mh(parser.gyg, parser, [pivot.asc_getDataRef()]);
                    // The native shift updates the source address but does not refresh the pivot cache.
                    if (owner.Hb === model && start <= output[last]
                            || source && source.ec === model && (insert ? start > source.Gb[first] && start <= source.Gb[last]
                                : start <= source.Gb[last] && end >= source.Gb[first])) fail('ROW_STRUCTURE_PIVOT');
                });
            });
        }
        var bandMessages = {
            INVALID_SHEET_INDEX:'工作表位置超出范围。请重读 sheets，填写从 0 起的目标位置。',
            UNSUPPORTED_SHEET_CONTENT:'编辑器无法完整复制此表的对象。请在 Excel 中复制并核对对象。',
            ROW_ANNOTATION_SHIFT:'删行会使批注或链接留在旧位置。请选择这些对象下方的行。',
            COLUMN_ANNOTATION_SHIFT:'删列会使批注或链接留在旧位置。请选择这些对象右侧的列。',
            ROW_STRUCTURE_CHART_SOURCE:'删除会影响图表数据引用，编辑器不会更新引用。请选择图表数据之外且不会移动该数据的行列。',
            RANGE_EDIT_OBJECT:'此操作会让超链接、批注、条件格式或图表引用丢失或留在旧位置。请缩小范围避开受影响对象，或在 Excel 中完成操作并核对。',
            ROW_STRUCTURE_ACTIVE_FILTER:'当前筛选影响行列移动。请先清除筛选条件，再修改整行或整列。',
            ROW_STRUCTURE_ARRAY:'该操作会切穿或删除数组公式区域。请移动整个数组区域，或选择数组以外的行列。',
            ROW_STRUCTURE_PIVOT:'该操作会改动数据透视表或其源数据，编辑器移动行列后不会刷新缓存。请先调整透视表及其数据源，再重试。',
            TABLE_ROW_BOUNDARY:'请选择表格数据行，避开表头和汇总行，并至少保留一条数据。',
            TABLE_COLUMN_BOUNDARY:'至少保留表格中的一列。',
            TABLE_CALCULATED_FORMULA:'计算列公式无法解析。请先检查该列的公式定义。',
            DIMENSION_FILTERED_ROW:'这行的可见状态由筛选控制。请先清除相关筛选。',
            TABLE_SORT_RANGE:'请选择含所有列的表格数据区，可包含表头，须排除汇总行。',
            PIVOT_SORT_UNSUPPORTED:'请选择透视表以外的区域，或在透视表中使用其专用排序。',
            UNSUPPORTED_MERGED_SORT:'排序区域含合并单元格。请先取消合并。',
            UNSUPPORTED_ARRAY_SORT:'排序区域含数组公式。请选择数组公式以外的区域。',
            MULTICELL_LINK_SORT:'区域含跨多个单元格的链接。请排除该链接或使用单格链接。',
            EXCEL_TABLE_PIVOT_SOURCE:'此表格是数据透视表的数据源。请先移除使用它的透视表，或改用其他来源，再尝试转换。'
        };
        var conflictExpectedFields = {
            set_cell_value:'cells 中目标单元格的 expected', set_cell_formula:'cells 中目标单元格的 expected', clear_cell:'cells 中目标单元格的 expected',
            set_cell_format:'cells 中目标单元格的 expected', set_range_values:'rangeExpected', set_range_format:'rangeExpected',
            clear_range:'rangeExpected', set_cell_hyperlink:'cells 中目标单元格的 expected',
            set_chart:'图表的 chartExpected', delete_chart:'图表的 chartExpected', insert_chart:'工作表 structure.expected',
            set_pivot_fields:'透视表的 expected', refresh_pivot_table:'透视表的 expected', delete_pivot_table:'透视表的 expected',
            set_workbook_protection:'workbookProtection.expected', set_sheet_protection:'protection.expected',
            set_sheet_properties:'工作表的 propertiesExpected', delete_sheet:'工作表的 expected', copy_sheet:'工作表的 expected',
            move_sheet:'workbookExpected', add_sheet:'workbookExpected',
            set_excel_table:'表格的 expected', create_excel_table:'工作表 structure.expected', convert_excel_table:'表格的 expected',
            add_cell_note:'cells 中目标单元格的 expected', edit_cell_note:'批注的 expected', delete_cell_note:'批注的 expected',
            set_data_validation:'validationExpected', remove_data_validation:'validationExpected',
            set_sheet_drawing:'drawings 中目标对象的 expected', delete_sheet_drawing:'drawings 中目标对象的 expected',
            insert_sheet_image:'drawingsExpected', insert_sheet_text_box:'drawingsExpected', insert_sheet_shape:'drawingsExpected',
            set_row_height:'rows 中目标行的 expected', set_row_hidden:'rows 中目标行的 expected',
            set_column_width:'columns 中目标列的 expected', set_column_hidden:'columns 中目标列的 expected',
            delete_rows:'目标行段的 rowReadExpected', replace_matches:'相同查找条件返回的 expected', set_outline:'outline.expected',
            add_defined_name:'definedNamesExpected', change_defined_name:'definedNamesExpected', delete_defined_name:'definedNamesExpected',
            insert_cells:'rangeEditExpected', delete_cells:'rangeEditExpected', copy_range:'rangeEditExpected', cut_range:'rangeEditExpected', fill_series:'rangeEditExpected',
            set_print_settings:'pageSetup.expected', sort_range:'rangeExpected', merge_cells:'rangeExpected',
            set_filter_criteria:'目标筛选的 expected（structure.filter 或表格筛选）', clear_filter_criteria:'目标筛选的 expected（structure.filter 或表格筛选）',
            set_conditional_format:'structure.conditionalFormats 中目标规则的 expected', delete_conditional_format:'structure.conditionalFormats 中目标规则的 expected',
            insert_rows:'structure.expected', insert_columns:'structure.expected', delete_columns:'structure.expected', rename_sheet:'structure.expected',
            freeze_panes:'structure.expected', set_autofilter:'structure.expected', remove_autofilter:'structure.expected', unmerge_cells:'structure.expected',
            add_conditional_format:'structure.expected', create_pivot_table:'structure.expected'
        };
        function deletion(kind, id) { return { deleted:{ kind:kind, id:String(id) } }; }
        function rowNumber(address) { return Number(address.match(/[0-9]+$/)[0]) - 1; }
        function canonicalStyle(style) {
            if (!style) return style;
            style = JSON.parse(JSON.stringify(style));
            var fill = style.fields.fill, pattern = fill && fill.fields.Uv;
            // OOXML round trips populate the unused background of a solid fill.
            if (pattern && pattern.fields.Ey === window.Asc.c_oAscPatternType.Solid) pattern.fields.bgColor = null;
            var border = style.fields.border, edges = ['b', 'd', 'iv', 'nA', 'qe', 'r', 't'];
            // Reopened files materialize the default empty border. Keep every visible edge and diagonal flag.
            if (border && border.type === 'hp' && Object.keys(border.fields).every(function (key) {
                var edge = border.fields[key];
                if (key === 'OE' || key === 'RB') return edge === false || edge == null;
                return edges.includes(key) && (edge == null || edge.type === 'FV' && edge.fields.jl === 0);
            })) style.fields.border = null;
            else if (border && border.type === 'hp') edges.forEach(function (key) {
                var edge = border.fields[key];
                // Native paste materializes a color on invisible edges, which the file omits.
                if (edge && edge.fields.jl === 0) edge.fields = { c:null, jl:0, w:0 };
            });
            var align = style.fields.align;
            // A saved local alignment gains applyAlignment=true. Explicit inheritance is distinct.
            if (align) {
                var f = align.fields;
                if (f.docsysApplyAlignment == null) f.docsysApplyAlignment = true;
                // Resetting indent leaves a default alignment object that the saved file omits.
                if (f.docsysApplyAlignment !== false && f.docsysHorizontal == null && !f.docsysReadingOrder
                        && !f.Lz && !f.XI && !f.VS && !f.BE && !f.angle && !f.uL && !f.wrap) style.fields.align = null;
            }
            return style;
        }
        function canonicalCellSignature(state, mergedRange) {
            return signature({ sheet:{ id:'cell' }, address:mergedRange || 'state', content:state.content,
                style:canonicalStyle(state.style), effective:null, hyperlink:state.hyperlink });
        }
        function structuralCellSignature(state) {
            // Names and order survive file materialization; runtime sheet ids may not.
            return signature(Object.assign({}, state, { sheet: { id: state.sheet.name, name: state.sheet.name },
                style: canonicalStyle(state.style), effective: null }));
        }
        function structuralRowSignature(state) {
            var copy = Object.assign({}, state, { sheet: { id: state.sheet.name, name: state.sheet.name }, props: Object.assign({}, state.props) });
            copy.props.vLa = copy.props.vLa === true;
            // Saving materializes automatic heights; only a custom height is an edit.
            if (copy.axis === 'row' && !copy.props.vLa) { copy.props.wb = null; copy.autoHeight = false; }
            return signature({ sheet: copy.sheet, address: copy.axis + ':' + copy.index,
                content: [dimensionSignature(copy), canonicalStyle(copy.style) || null] });
        }
        function formulaStates(excluded) {
            var formulas = [];
            Api.GetSheets().forEach(function (owner) {
                owner.Hb.Jld(function (raw) {
                    if (raw.$K() && !excluded(owner, raw)) formulas.push({ sheet:identity(owner), address:a1(raw.Uc, raw.bd), formula:raw.Ps() });
                });
            });
            return formulas;
        }
        function guardDeletion(target, axis, first, last) {
            var model = target.Hb;
            if (model.Wi && model.Wi.bda() || model.Fh.some(function (table) { return table.bda() || table.Bod(); })) fail('ROW_STRUCTURE_ACTIVE_FILTER');
            guardBand(target, axis, first, last, false);
            var rows = axis === 'row';
            var affected = rows ? new window.Asc.Range(0, first, 16383, 1048575) : new window.Asc.Range(first, 0, 16383, 1048575);
            if (model.NQ.some(function (note) { return !note.asc_getDocumentFlag() && affected.contains(note.bd, note.Uc); })
                    || model.FI.get(affected).all.length) fail(rows ? 'ROW_ANNOTATION_SHIFT' : 'COLUMN_ANNOTATION_SHIFT');
            if (chartSourcesIntersect(model, affected)) fail('ROW_STRUCTURE_CHART_SOURCE');
            model.Fh.forEach(function (table) {
                var bounds = table.ac;
                if (axis === 'column') {
                    if (first <= bounds.za && last >= bounds.Za) fail('TABLE_COLUMN_BOUNDARY');
                } else {
                    var lastData = bounds.Wa - Number(table.HDa());
                    if (first <= bounds.Wa && last >= bounds.ya && (first <= bounds.ya || last > lastData
                            || first === bounds.ya + 1 && last === lastData)) fail('TABLE_ROW_BOUNDARY');
                }
            });
        }
        function rowProofsFromRead(target, first, count) {
            var band = rowBand(target, first - 1, first + count - 2), proofs = new Map();
            var cellsByRow = new Map();
            Object.keys(band.cells).sort().forEach(function (address) {
                var row = rowNumber(address) + 1;
                if (row < first || row >= first + count) return;
                if (!cellsByRow.has(row)) cellsByRow.set(row, []);
                cellsByRow.get(row).push(structuralCellSignature(band.cells[address]));
            });
            var notes = sortNotes(target, new window.Asc.Range(0, first - 1, 16383, first + count - 2));
            for (var row = first; row < first + count; row++) {
                var dim = band.rows[row - 1];
                proofs.set(row, signature({ sheet:identity(target), address:String(row), content:[cellsByRow.get(row) || [], dim && structuralRowSignature(dim), notes.filter(function (note) { return rowNumber(note[0]) + 1 === row; })] }));
            }
            return proofs;
        }
        function rowReadStructure(target) {
            return JSON.stringify([Api.GetSheets().map(identity), target.Hb.Fh.map(tableFacts), structuralNames()]);
        }
        function rowReadExpected(target, row, count) {
            var reads = window.docsysRowReads || (window.docsysRowReads = new WeakMap());
            if (!reads.has(target.Hb)) reads.set(target.Hb, new Map());
            var entries = reads.get(target.Hb), proofs = rowProofsFromRead(target, row, count);
            var structure = rowReadStructure(target);
            var value = signature({ sheet:identity(target), address:row + ':' + count, content:[structure, Array.from(proofs.values())] });
            if (!entries.has(value) && entries.size >= 64) entries.delete(entries.keys().next().value);
            entries.set(value, { structure:structure, proofs:proofs });
            return value;
        }
        function rowReadMatches(target, op) {
            var read = window.docsysRowReads?.get(target.Hb)?.get(op.expected);
            if (!read || read.structure !== rowReadStructure(target)) return false;
            return Array.from(rowProofsFromRead(target, op.row, op.count)).every(function (item) {
                return read.proofs.get(item[0]) === item[1];
            });
        }
        function operationTarget(op) {
            if (op.op === 'replace_matches') return sheetView(Api.GetActiveSheet());
            if (structureOperation(op)) return structureTarget(op);
            var target = sheet(op.sheet, op.sheetId);
            if (outlineOrNameOperation(op.op)) return sheetView(target);
            if (op.op === 'delete_rows') return { target: target, axis: 'row', index: op.row - 1, selected: target.GetRows(op.row + ':' + (op.row + op.count - 1)) };
            if (dimensionOperation(op)) {
                var axis = op.op.indexOf('set_row_') === 0 ? 'row' : 'column', index = op[axis] - 1;
                return { target: target, axis: axis, index: index, selected: dimensionRange(target, axis, index) };
            }
            var selected = range(target, op.range === undefined ? op.cell : op.range, op.range === undefined);
            var b = selected.Zh.Gb;
            if ((b.Wa - b.ya + 1) * (b.Za - b.za + 1) > 1000) fail('RANGE_TOO_LARGE');
            return { target: target, selected: selected };
        }
        function scopedPlan(ops, lockedPlan) {
            if (!Array.isArray(request.targets) || !request.targets.length || request.targets.length > 64) fail('INVALID_SCOPE');
            var anchors = [], bySheet = new Map(), seen = new Set();
            request.targets.forEach(function (anchor) {
                if (anchor && anchor.receipt) fail('INVALID_SCOPE');
                var resolved;
                try { resolved = resolveAnchor(anchor); }
                catch (error) { fail(error.message === 'ANCHOR_EXPIRED' ? 'SCOPE_TARGET_EXPIRED' : 'INVALID_SCOPE'); }
                // Null proof is useful for locating a blank selection locally, but cannot
                // establish a fixed anchored edit across collaboration or structural shifts.
                if (anchor.proof === null) fail('SCOPE_UNSUPPORTED_TARGET');
                if (seen.has(resolved.key)) return;
                seen.add(resolved.key);
                anchors.push(resolved);
                var bounds = bySheet.get(resolved.target.Hb) || [];
                bySheet.set(resolved.target.Hb, bounds.concat(resolved.ranges.map(function (raw) { return raw.Gb; })));
            });
            var edits = ops.map(function (op, index) {
                // A formula may spill, and a structural or dimension edit extends
                // beyond a cell rectangle. Do not infer their writable footprint.
                if (!op || op.op === 'delete_rows' || structureOperation(op) || outlineOrNameOperation(op.op) || op.op === 'set_cell_formula' || dimensionOperation(op)
                        || (op.sheet === undefined && op.sheetId === undefined)) fail('SCOPE_VIOLATION');
                var resolved;
                try { validate(op); resolved = operationTarget(op); }
                catch (error) { fail('SCOPE_VIOLATION'); }
                var model = resolved.target.Hb, bounds = resolved.selected.Zh.Gb, allowed = bySheet.get(model);
                if (!allowed || resolved.selected.Zh.Hb !== model || (lockedPlan && (lockedPlan.edits[index].target.Hb !== model
                        || addressOf(lockedPlan.edits[index].selected.Zh.Gb) !== addressOf(bounds)))) fail('SCOPE_VIOLATION');
                if (model.TJ() || model.Fh.some(function (table) {
                    return table.ac.vr(bounds);
                })) fail('SCOPE_UNSUPPORTED_TARGET');
                for (var row = bounds.ya; row <= bounds.Wa; row++) for (var col = bounds.za; col <= bounds.Za; col++) {
                    if (!allowed.some(function (b) { return row >= b.ya && row <= b.Wa && col >= b.za && col <= b.Za; })) fail('SCOPE_VIOLATION');
                    var cell = resolved.target.GetRangeByNumber(row, col), content = cell.Zh.CR();
                    if (cell.Zh.uCa() || (content && content.V4b)) fail('SCOPE_UNSUPPORTED_TARGET');
                }
                return resolved;
            });
            return { anchors: anchors, edits: edits };
        }
        function hex(color) {
            return color ? '#' + [color.xK(), color.qX(), color.oX()].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('').toUpperCase() : null;
        }
        function colorSource(color) {
            return color instanceof sdk.qq ? { theme:color.Sd, tint:color.eQ || 0,
                base:hex(sdk.gja.wca(color.Sd, null)) } : null;
        }
        function readCell(target, cell, formatOnly) {
            var raw = cell.Zh;
            var effective = raw.Owd(), font = raw.zM(), alignment = raw.JHa(), align = alignment.Lz;
            var numberFormat = effective && effective.Mj;
            var fill = raw.vY(), pattern = fill.Uv, fillTypes = window.Asc.c_oAscPatternType;
            var fillColor = raw.Lyc();
            var fillType = fill.mF ? 'gradient' : !pattern || pattern.Ey === fillTypes.None ? 'none'
                : pattern.Ey === fillTypes.Solid ? 'solid' : 'pattern';
            var vertical = window.Asc.aH, borders = {}, nativeBorder = raw.b0(raw.Gb.ya, raw.Gb.za);
            Object.keys(borderSides).forEach(function (side) {
                var edge = nativeBorder[borderSides[side]], style = edge ? borderStyles[edge.jl] : 'none';
                var colorKind = !edge || edge.jl === 0 ? null : edge.docsysColorSource === -1 ? 'automatic'
                    : edge.docsysColorSource === 64 ? 'systemForeground' : edge.c ? 'explicit'
                    : edge.docsysColorSource === undefined ? 'omitted' : 'unknown';
                borders[side] = { style: style || 'unknown', colorKind: colorKind,
                    color: colorKind === 'explicit' ? hex(edge.c) : null,
                    colorSource: colorKind === 'explicit' ? colorSource(edge.c) : null };
            });
            var format = { locked:raw.zUa() !== false, bold: font.rCa(), italic: font.Ewa(), font: font.Si(), size: font.eB(),
                    color: hex(font.z2()), fill: hex(fillColor), fillType: fillType, numberFormat: raw.eha(),
                    numberFormatId:numberFormat && numberFormat.id != null ? numberFormat.id : null,
                    colorSource: colorSource(font.z2()), fillSource: colorSource(fillColor),
                    wrapText: alignment.wrap === true,
                    underline:underlines[font.E1a()], strike:font.Efb(), vertical:scripts[font.J1b()], indent:alignment.XI || 0,
                    alignmentInherited: alignment.docsysApplyAlignment === false,
                    textRotation: alignment.angle == null ? 0 : alignment.angle,
                    shrinkToFit: alignment.BE === true,
                    readingOrder: alignment.docsysReadingOrder == null ? 0 : alignment.docsysReadingOrder,
                    verticalAlignment: alignment.uL === vertical.Qa ? 'top' : alignment.uL === vertical.hl ? 'center' : alignment.uL === vertical.Ta || alignment.uL == null ? 'bottom' : alignment.uL === vertical.uab ? 'justify' : alignment.uL === vertical.Z9a ? 'distributed' : 'unknown',
                    borders: borders,
                    alignment: alignment.docsysHorizontal != null ? ['center','continuous','distributed','fill','general','justify','left','right','centerContinuous'][alignment.docsysHorizontal]
                        : align === window.AscCommon.Rq ? 'left' : align === window.AscCommon.vF ? 'right' : align === window.AscCommon.vw ? 'center' : align === window.AscCommon.jU ? 'justify' : align === window.AscCommon.a6d ? 'centerContinuous' : 'general' };
            if (formatOnly) return { format:format };
            var state = snapshot(target, cell);
            var value = '', valueType = 'blank';
            if (state.content) {
                var v = unpack(state.content.value);
                value = v.Hd != null ? (v.type === window.AscCommon.eP.uha ? v.Hd === 1 : v.Hd) : cell.GetValue2();
                valueType = v.type === window.AscCommon.eP.Error ? 'error' : v.type === window.AscCommon.eP.String ? 'string'
                    : v.type === window.AscCommon.eP.uha ? 'boolean' : 'number';
            }
            var textRuns = null;
            if (valueType === 'string' && !raw.$K() && v.vn) {
                var offset = 0;
                textRuns = v.vn.map(function (part) {
                    var effectiveFont = font.clone();
                    // Zero is a valid double underline, so do not use the SDK's truthy merge.
                    if (part.format) ['fn','scheme','BC','b','gn','$p','jl','rw','c'].forEach(function (key) {
                        if (part.format[key] != null) effectiveFont[key] = part.format[key];
                    });
                    var run = { start:offset, end:offset + part.text.length, text:part.text, format:{
                        bold:effectiveFont.rCa(), italic:effectiveFont.Ewa(), font:effectiveFont.Si(), size:effectiveFont.eB(),
                        color:hex(effectiveFont.z2()), colorSource:colorSource(effectiveFont.z2()),
                        underline:underlines[effectiveFont.E1a()], strike:effectiveFont.Efb(), vertical:scripts[effectiveFont.J1b()] } };
                    offset = run.end; return run;
                });
            }
            return { address: state.address, value: value, valueType: valueType, formula: raw.$K() ? '=' + raw.Ps() : null, text: cell.GetText(), textRuns:textRuns,
                mergedRange:state.mergedRange, hyperlink:readCellHyperlink(state.hyperlink, cell.GetText()),
                format: format, editableFormat: editableCellFormat(format),
                expected: cellExpected(state) };
        }
        function editableCellFormat(format) {
            var fields = Object.fromEntries(Object.keys(formatSetters).filter(function (key) {
                return format[key] != null && format[key] !== 'unknown';
            }).map(function (key) { return [key, format[key]]; }));
            if (format.alignmentInherited || !['left','right','center','justify'].includes(format.alignment)) delete fields.alignment;
            if (format.colorSource) delete fields.color;
            if (format.fillSource || format.fillType !== 'solid') delete fields.fill;
            fields.borders = Object.fromEntries(Object.entries(format.borders).filter(function (pair) {
                var edge = pair[1];
                return edge.style !== 'unknown' && (edge.style === 'none' || edge.color && !edge.colorSource);
            }).map(function (pair) {
                var edge = pair[1];
                return [pair[0], edge.style === 'none' ? { style:edge.style } : { style:edge.style, color:edge.color }];
            }));
            if (!Object.keys(fields.borders).length) delete fields.borders;
            return fields;
        }
        function restore(cell, state, after) {
            var raw = cell.Zh, content = state.content;
            if (!after || signature({ sheet: state.sheet, address: state.address, content: content })
                    !== signature({ sheet: after.sheet, address: after.address, content: after.content })) {
                raw.Fca(content ? new sdk.IVa(content.formula, unpack(content.value), content.array ? range(Api.GetSheet(state.sheet.name), content.array, false).Zh.Gb : undefined) : new sdk.IVa(null, new sdk.ora()));
            }
            // A content-only round must not replay styles through the SDK's
            // collaboration history, which can lose untouched font metadata.
            if (!after || signature({ sheet: state.sheet, address: state.address, style: state.style })
                    !== signature({ sheet: after.sheet, address: after.address, style: after.style })) raw.Pk(unpack(state.style));
        }
        // A single-cell hyperlink is part of the cell's expected state.
        function hyperlinkState(raw) {
            var entry = raw.Hb.FI.get(raw.Gb).all[0];
            if (!entry) return null;
            var state = hyperlinkFields(entry.data);
            if (!entry.Gb.isEqual(raw.Gb)) state.range = addressOf(entry.Gb);
            return state;
        }
        function readCellHyperlink(state, displayText) {
            return state && Object.assign({}, state, { displayText:displayText });
        }
        var noteOps = ['add_cell_note', 'edit_cell_note', 'delete_cell_note'];
        var noteFields = ['Text', 'UserName', 'UserId', 'ProviderId', 'Time', 'OnlyOfficeTime', 'QuoteText', 'Solved', 'Guid', 'UserData'];
        function noteState(note) {
            if (!note) return null;
            var state = {};
            noteFields.forEach(function (field) { state[field] = note['asc_get' + field](); });
            state.replies = Array.from({ length:note.asc_getRepliesCount() }, function (_, i) { return noteState(note.asc_getReply(i)); });
            return state;
        }
        function noteProof(state) {
            return state && [state.Text, state.UserName, !!state.Solved, state.replies.map(noteProof)];
        }
        function noteExpected(target, address, state) {
            return signature({ sheet:{id:'note'}, address:'state', content:[state.Guid, noteProof(state)] }).replace('xlsx-v1:', 'xlsx-note-v1:');
        }
        function publicNote(note) {
            return { id:note.asc_getId(), author:note.asc_getUserName(), text:note.asc_getText(),
                solved:note.asc_getSolved(), replies:Array.from({ length:note.asc_getRepliesCount() }, function (_, i) {
                    return publicNote(note.asc_getReply(i));
                }) };
        }
        function readCellComments(target, bounds) {
            return target.Hb.NQ.filter(function (note) {
                return !note.asc_getDocumentFlag() && bounds.contains(note.asc_getCol(), note.asc_getRow());
            }).map(function (note) {
                var address = a1(note.asc_getRow(), note.asc_getCol());
                return Object.assign({ cell:address, expected:noteExpected(target, address, noteState(note)) }, publicNote(note));
            });
        }
        function nativeNote(target, raw) {
            return target.Hb.NQ.find(function (note) {
                return !note.asc_getDocumentFlag() && note.asc_getRow() === raw.ya && note.asc_getCol() === raw.za;
            }) || null;
        }
        function noteLock(target, bounds) {
            var note = nativeNote(target, bounds);
            return note && Api.cj.ija(sdk.$ud.Object, null, 'comment_' + target.Hb.Cd(), note.asc_getId());
        }
        function materializeNote(state) {
            var note = new window.Asc.asc_CCommentData();
            noteFields.forEach(function (field) {
                if (state[field] != null) note['asc_put' + field](state[field]);
            });
            state.replies.forEach(function (reply) { note.asc_addReply(materializeNote(reply)); });
            return note;
        }
        function updateNote(target, bounds, current, desired) {
            var controller = Api.zc.Qf(target.GetIndex()).YO;
            if (!desired) {
                controller.v6b(current.asc_getId(), false, true, true);
            } else if (current) {
                controller.ZYc(current.asc_getId(), materializeNote(desired), false, false, true, true);
            } else {
                var note = materializeNote(desired);
                note.asc_putDocumentFlag(false);
                note.asc_putRow(bounds.ya); note.asc_putCol(bounds.za);
                controller.APa(note, true);
            }
            var view = Api.zc.Qf(target.GetIndex());
            if (view === activeView()) view.Ed();
        }
        function applyCellNote(op, resolved, summarize) {
            var target = resolved.target, cell = resolved.selected, raw = cell.Zh, bounds = raw.Gb;
            if (raw.uCa()) fail('UNSUPPORTED_NOTE_CELL');
            var address = addressOf(bounds), current = nativeNote(target, bounds), before = noteState(current), desired;
            if (op.op === 'add_cell_note') {
                if (current) fail('NOTE_ALREADY_EXISTS');
                var now = new Date();
                desired = { Text:op.text, UserName:Api.wn.i5b(), UserId:Api.wn.Qka(), Solved:false, Guid:AscCommon.Ara(),
                    Time:String(now.getTime() - now.getTimezoneOffset() * 60000), OnlyOfficeTime:String(now.getTime()), replies:[] };
            } else {
                if (!current) fail('NOTE_NOT_FOUND');
                if (op.op === 'edit_cell_note' && before.Text === op.text) return { cell:address, note:publicNote(current) };
                desired = op.op === 'edit_cell_note' ? Object.assign({}, before, { Text:op.text }) : null;
            }
            updateNote(target, bounds, current, desired);
            var after = nativeNote(target, bounds);
            if (JSON.stringify(noteProof(noteState(after))) !== JSON.stringify(noteProof(desired))) fail('NOTE_NOT_APPLIED');
            summarize({ cell:address, noteBefore:before, noteAfter:noteState(after) });
            return { cell:address, ...(after ? { note:publicNote(after) } : deletion('comments', address)) };
        }
        function validateCellHyperlink(op) {
            if (op.remove !== undefined && typeof op.remove !== 'boolean') fail('INVALID_HYPERLINK');
            if (op.remove) {
                if (['url', 'location', 'displayText', 'tooltip'].some(function (key) { return op[key] !== undefined; })) fail('INVALID_HYPERLINK');
                return;
            }
            if ((op.url === undefined) === (op.location === undefined)) fail('INVALID_HYPERLINK');
            if (op.url !== undefined) {
                if (typeof op.url !== 'string' || !/^(?:(?:https?|ftp):[/][/]|mailto:).+/i.test(op.url)
                        || op.url.trim() !== op.url || Array.from(op.url).some(function (ch) { return ch.charCodeAt(0) < 32; })
                        || op.url.length > window.Asc.fMa || sdk.HEe(op.url) > window.Asc.fMa) fail('INVALID_HYPERLINK_URL');
                try { new window.URL(op.url); } catch (error) { fail('INVALID_HYPERLINK_URL'); }
            } else if (typeof op.location !== 'string' || !op.location.includes('!')) fail('INVALID_HYPERLINK_LOCATION');
            if (op.displayText !== undefined && (typeof op.displayText !== 'string' || !op.displayText || op.displayText.length > 32767)) fail('INVALID_HYPERLINK_TEXT');
            if (op.tooltip !== undefined && (typeof op.tooltip !== 'string' || op.tooltip.length > window.Asc.G9d)) fail('INVALID_HYPERLINK_TOOLTIP');
        }
        function cellHyperlinkLocation(value) {
            var separator = value.lastIndexOf('!'), name = value.slice(0, separator);
            if (name.startsWith("'") && name.endsWith("'")) name = name.slice(1, -1).split("''").join("'");
            var linked = Api.GetSheet(name);
            if (!linked) fail('INVALID_HYPERLINK_LOCATION');
            try { return { sheet:linked.GetName(), address:addressOf(range(linked, value.slice(separator + 1), false).Zh.Gb) }; }
            catch (error) { fail('INVALID_HYPERLINK_LOCATION'); }
        }
        function nativeCellHyperlink(raw, state, destination) {
            var link = new window.Asc.asc_CHyperlink();
            if (state.url) link.asc_setHyperlinkUrl(state.url);
            if (destination) {
                link.asc_setSheet(destination.sheet);
                link.asc_setRange(destination.address);
            } else if (state.location) link.asc_setLocation(state.location);
            link.asc_setTooltip(state.tooltip);
            link.d0.ac = raw;
            if (!link.d0.cl()) fail('INVALID_HYPERLINK');
            return link.d0;
        }
        function hyperlinkFields(link) {
            return { url:link.Th || null, location:link.THa() || null, tooltip:link.IE || null };
        }
        function restoreCellHyperlink(cell, before, after) {
            var raw = cell.Zh;
            if (JSON.stringify(before.hyperlink) !== JSON.stringify(after.hyperlink)) {
                // Preserve the cell style here. restore() separately replays any style delta.
                if (before.hyperlink) raw.due(nativeCellHyperlink(raw, before.hyperlink), true);
                else raw.tnb();
            }
            restore(cell, before, after);
        }
        function applyCellHyperlink(op, resolved, summarize) {
            var target = resolved.target, cell = resolved.selected, raw = cell.Zh, before = snapshot(target, cell);
            if (target.Hb.TJ() || target.Hb.khb([raw.Gb]) || raw.uCa() || before.content && before.content.array
                    || before.hyperlink && before.hyperlink.range) fail('UNSUPPORTED_HYPERLINK_CELL');
            var link = op.remove ? null : nativeCellHyperlink(raw, op, op.location && cellHyperlinkLocation(op.location));
            if (!link && !before.hyperlink) fail('HYPERLINK_NOT_FOUND');
            var next = link && hyperlinkFields(link), label = op.displayText;
            if (link && label === undefined && !before.content) label = next.url || next.location;
            var after;
            try {
                if (label !== undefined) apply(cell, { op:'set_cell_value', value:label });
                // These are the native model methods used by the view's hyperlink commands.
                // The workbook lock is already held. Keep the existing cell font and rich-text runs.
                if (link) raw.due(link, true);
                else raw.tnb();
                after = snapshot(target, cell);
                if (JSON.stringify(after.hyperlink) !== JSON.stringify(next) || label !== undefined && cell.GetValue2() !== label) fail('HYPERLINK_NOT_APPLIED');
            } catch (error) {
                restoreCellHyperlink(cell, before, snapshot(target, cell));
                throw error;
            }
            if (signature(before) !== signature(after)) summarize({ cell:after.address, before:before, after:after });
            var displayText = cell.GetText();
            return { cell:after.address, hyperlink:readCellHyperlink(after.hyperlink, displayText), displayText:displayText,
                ...(link ? {} : deletion('cells.hyperlink', after.address)) };
        }
        function describeCellHyperlink(patch) {
            function describe(state) {
                var link = state.hyperlink;
                if (!link) return '无超链接；' + describeCell(state);
                return describeCell(state) + ' → ' + (link.url || link.location) + (link.tooltip ? '（提示：' + link.tooltip + '）' : '');
            }
            return { sheet:patch.sheet, address:patch.cell, label:patch.after.hyperlink ? '设置超链接' : '移除超链接',
                before:describe(patch.before), after:describe(patch.after) };
        }
        function color(value) {
            if (typeof value !== 'string' || !/^#[0-9a-f]{6}$/i.test(value)) fail('INVALID_COLOR');
            // Cell styles take a spreadsheet color, not the drawing color returned by CreateRGBColor.
            return sdk.wga(parseInt(value.slice(1, 3), 16), parseInt(value.slice(3, 5), 16), parseInt(value.slice(5), 16));
        }
        function dimensionOperation(op) { return op && ['set_row_height', 'set_column_width', 'set_row_hidden', 'set_column_hidden'].includes(op.op); }
        function dimensionRange(target, axis, index) {
            if (axis === 'row') return target.GetRows(index + 1);
            var address = target.GetRangeByNumber(0, index).GetAddress(false, false, 'xlA1');
            return target.GetCols(address.replace(/[0-9]+$/, ''));
        }
        function dimensionSnapshot(target, axis, index) {
            var model = target.Hb, props, autoHeight = false;
            if (axis === 'row') model.LHb(index, function (row) {
                props = row ? row.tfb() : new sdk.rPe(); autoHeight = row ? row.YUg() : false;
            });
            else { var column = model.dza(index); props = column ? column.sMa() : new sdk.qPe(); }
            var fields = {};
            Object.keys(props).sort().forEach(function (key) { fields[key] = props[key] == null ? null : props[key]; });
            return { sheet: identity(target), axis: axis, index: index, props: fields, autoHeight: autoHeight };
        }
        function dimensionSignature(state) {
            var props = Object.assign({}, state.props), autoHeight = state.autoHeight;
            props.aZa = props.aZa || 0; props.BEa = props.BEa === true; props.s_ = props.s_ === true;
            if (state.axis === 'row') {
                // Reopening a saved custom height clears the drawing cache flag.
                // The exact custom height and all persistent row properties still participate in the signature.
                if (props.vLa === true) autoHeight = false;
                // Drawing can cache the default automatic height even when no height is stored.
                else if (props.wb == null || props.wb === sdk.f2b.oca && autoHeight) { props.wb = null; autoHeight = false; }
            }
            return signature({ sheet: state.sheet, address: state.axis + ':' + state.index, content: [props, autoHeight] }).replace('xlsx-v1:', 'xlsx-dimension-v1:');
        }
        function readDimension(target, axis, index) {
            var state = dimensionSnapshot(target, axis, index), props = state.props, result = {
                hidden: props.s_ === true, outlineLevel:props.aZa || 0, collapsed:props.BEa === true, expected: dimensionSignature(state) };
            if (axis === 'row') {
                result.row = index + 1; result.height = props.wb > 0 ? props.wb : sdk.f2b.oca;
                // LHb substitutes the sheet default row; native properties require an actual row.
                target.Hb.lDa(index, function (row) {
                    result.nativeHeight = row ? row.wb : null;
                    result.autoHeight = row ? row.YUg() : false;
                    result.customHeight = row ? row.ofb() : false;
                });
            } else {
                result.column = index + 1; result.width = target.GetRangeByNumber(0, index).GetColumnWidth(); result.nativeWidth = props.width; result.customWidth = props.PT === true; result.bestFit = props.BN === true;
            }
            return result;
        }
        function restoreDimension(target, state) {
            var model = target.Hb, rowAxis = state.axis === 'row', history = window.AscCommon.History, before;
            var props = new sdk[rowAxis ? 'rPe' : 'qPe']();
            Object.keys(state.props).forEach(function (key) { props[key] = state.props[key]; });
            if (rowAxis) model.F_a(state.index, function (row) {
                before = row.tfb(); row.sJe(props); row.lte(state.autoHeight);
                history.ia(sdk.Dt, window.AscCH.zpc, model.Cd(), row.Rr(), new sdk.jBe(state.index, true, before, row.tfb()));
                model.nJa(props.BEa === true, null, row);
            });
            else {
                var column = model.ypa(state.index); before = column.sMa(); column.Z0e(props); model.cJb(column);
                history.ia(sdk.Dt, window.AscCH.UVb, model.Cd(), column.Rr(), new sdk.jBe(state.index, false, before, column.sMa()));
                model.mJa(props.BEa === true, null, column);
            }
        }
        function applyDimension(target, axis, index, op) {
            var next = dimensionSnapshot(target, axis, index);
            if (op.op === 'set_row_height') { next.props.wb = op.height; next.props.vLa = true; next.props.s_ = false; }
            else if (op.op === 'set_column_width') { next.props.width = target.Hb.VEb(op.width); next.props.PT = true; next.props.BN = null; next.props.s_ = null; }
            else {
                if (axis === 'column' && op.hidden && next.props.width == null) {
                    var width = target.Hb.bVg(index); next.props.width = width < 0 ? sdk.f2b.f3b : width;
                }
                next.props.s_ = op.hidden;
            }
            restoreDimension(target, next);
            if (next.props.aZa || next.props.BEa) refreshOutline(target);
        }
        function autoWidthColumn(target, col) {
            var column = target.Hb.dza(col);
            return !target.Hb.TJ() && (!column || !column.FD() && column.PT !== true
                && (column.width == null || column.BN === true) && !column.Kq);
        }
        function fitNumericCells(target, bounds, summaries) {
            var columns = new Map();
            for (var col = bounds.za; col <= bounds.Za; col++) {
                if (!autoWidthColumn(target, col)) continue;
                var view = activeViewFor(target);
                for (var row = bounds.ya; row <= bounds.Wa; row++) {
                    var cell = view.fUa(col, row);
                    if (cell.lk() !== window.AscCommon.eP.Number || cell.ppb() || cell.uCa()) continue;
                    if (!columns.has(col)) columns.set(col, dimensionSnapshot(target, 'column', col));
                    var area = new window.Asc.Range(col, row, col, row);
                    view.vRf(area);
                    // The native Auto Fit command, with its grow-only option.
                    view.eQg([area], true);
                }
            }
            columns.forEach(function (before, column) {
                var after = dimensionSnapshot(target, 'column', column);
                if (dimensionSignature(before) !== dimensionSignature(after))
                    summaries.push({kind:'spreadsheet-dimension-v1', before:before, after:after, autoWidth:true});
            });
        }
        function rollbackAutoWidths(summaries) {
            for (var i = summaries.length - 1; i >= 0; i--) {
                var before = summaries[i].before;
                restoreDimension(Api.GetSheet(before.sheet.name), before);
            }
        }
        function outlineRead(target) {
            var model = target.Hb, settings = model.kv, state = {
                summaryBelow:!settings || settings.kga, summaryRight:!settings || settings.lga,
                rows:[], columns:[] };
            ['row', 'column'].forEach(function (axis) {
                var row = axis === 'row', groups = state[row ? 'rows' : 'columns'];
                var found = Api.zc.Qf(target.GetIndex()).CVg(!row).yDa;
                if (found) found.forEach(function (entries, level) {
                    entries.forEach(function (entry) {
                        var summary = (row ? state.summaryBelow : state.summaryRight) ? entry.end + 1 : entry.start - 1;
                        groups.push({ start:entry.start + 1, end:entry.end + 1, level:level, summary:summary + 1,
                            collapsed:summary >= 0 && summary < (row ? 1048576 : 16384) && dimensionSnapshot(target, axis, summary).props.BEa === true });
                    });
                });
            });
            state.expected = sheetStateExpected(target, 'outline', state);
            return state;
        }
        function editOutline(target, op, summaries) {
            var state = outlineRead(target), row = op.axis === 'row', model = target.Hb;
            if (model.TJ() || row && (model.E8 || model.Fh.length)) fail('OUTLINE_PROTECTED_OR_FILTERED');
            var start = op.start - 1, end = op.end - 1, max = row ? 1048576 : 16384;
            if (start > end || end - start >= 1000 || end >= max) fail('INVALID_OUTLINE_RANGE');
            var below = row ? state.summaryBelow : state.summaryRight, summary = below ? end + 1 : start - 1;
            var groups = state[row ? 'rows' : 'columns'];
            var group = groups.filter(function (g) { return g.start === op.start && g.end === op.end; }).pop();
            var before = [];
            for (var i = start; i <= end; i++) before.push(dimensionSnapshot(target, op.axis, i));
            if (summary >= 0 && summary < max) before.push(dimensionSnapshot(target, op.axis, summary));
            var changeLevel = op.outlineAction === 'group' || op.outlineAction === 'ungroup';
            if (changeLevel) {
                if (op.outlineAction === 'group' && before.slice(0, end - start + 1).some(function (d) { return d.props.aZa === 7; })) fail('OUTLINE_LEVEL_LIMIT');
                if (op.outlineAction === 'ungroup' && (!group || groups.some(function (g) {
                    return g.collapsed && g.start <= op.end && g.end >= op.start;
                }))) fail('OUTLINE_UNGROUP_REQUIRES_EXPANDED_GROUP');
                (row ? model.Tsh : model.Ssh).call(model, op.outlineAction === 'ungroup', start, end);
            } else {
                if (!group || summary < 0 || summary >= max) fail('OUTLINE_GROUP_NOT_FOUND');
                var collapsed = op.outlineAction === 'collapse';
                if (group.collapsed !== collapsed) {
                    var hidden = row ? model.mha : model.Ztc, dirty = model.m0a;
                    model.m0a = true; // Same path as the native outline button, which updates the summary separately.
                    try {
                        hidden.call(model, collapsed, start, end);
                        (row ? model.nJa : model.mJa).call(model, collapsed, summary);
                        if (!collapsed) groups.forEach(function (g) {
                            if (g !== group && g.collapsed && g.start <= op.end && g.end >= op.start)
                                hidden.call(model, true, Math.max(start, g.start - 1), Math.min(end, g.end - 1));
                        });
                    } finally { model.m0a = dirty; }
                }
            }
            refreshOutline(target);
            before.forEach(function (prior) {
                var after = dimensionSnapshot(target, op.axis, prior.index);
                if (dimensionSignature(prior) !== dimensionSignature(after)) summaries.push({ kind:'spreadsheet-dimension-v1', before:prior, after:after, outline:true });
            });
            return { outline:outlineRead(target) };
        }
        function refreshOutline(target) {
            var view = Api.zc.Qf(target.GetIndex());
            view.$cb(false); view.$cb(true); view.WBe(undefined, undefined, true);
        }
        function nameOperation(op) { return ['add_defined_name', 'change_defined_name', 'delete_defined_name'].includes(op); }
        function outlineOrNameOperation(op) { return op === 'set_outline' || nameOperation(op); }
        function definedNames() {
            var book = Api.fk, items = [];
            book.Dh.Qcb(function (name) {
                var native = name.eyb();
                if (!native.asc_getIsHidden() && !native.asc_getIsXlnm() && native.asc_getType() !== window.Asc.vga.table)
                    items.push({ name:native.asc_getName(), scope:name.gH == null ? null : book.lF(name.gH).Si(), reference:name.Oh });
            });
            return items.sort(function (a, b) { return nameKey(a).localeCompare(nameKey(b)); });
        }
        function nameKey(entry) { return JSON.stringify([entry.scope, entry.name.toLowerCase()]); }
        function namesExpected(names) {
            return signature({ sheet:{ id:'workbook', name:'workbook' }, address:'definedNames', content:names });
        }
        function writeName(before, after) {
            function native(entry) {
                return entry && new window.Asc.asc_CDefName(entry.name, entry.reference,
                    entry.scope === null ? null : Api.GetSheet(entry.scope).GetIndex());
            }
            var applied = after ? Api.fk.W7a(native(before), native(after)) : Api.fk.WDe(native(before));
            if (after && !applied) fail('DEFINED_NAME_NOT_APPLIED');
            Api.fk.Td.trigger('asc_onRefreshDefNameList');
            return applied;
        }
        function editName(target, op, summaries) {
            var names = definedNames(), scope = op.nameScope === 'sheet' ? target.GetName() : null;
            if (Api.ECc()) fail('WORKBOOK_PROTECTED');
            var key = nameKey({ name:op.definedName, scope:scope });
            var before = names.find(function (entry) { return nameKey(entry) === key; }) || null;
            if ((op.op === 'add_defined_name') === !!before) fail(before ? 'DEFINED_NAME_EXISTS' : 'DEFINED_NAME_NOT_FOUND');
            var after = null;
            if (op.op !== 'delete_defined_name') {
                var label = op.newName === undefined ? op.definedName : op.newName, scopeIndex = scope === null ? null : target.GetIndex();
                if ((!before || label.toLowerCase() !== before.name.toLowerCase()) && !Api.asc_checkDefinedName(label, scopeIndex).asc_getStatus()) fail('INVALID_DEFINED_NAME');
                var reference = op.reference === undefined ? before.reference : op.reference.replace(/^=/, '');
                var parsed = new sdk.NDa(reference, new sdk.JGb(target.Hb, 0, 0), target.Hb);
                if (!parsed.parse(false, false, new sdk.I3b())) fail('INVALID_NAME_REFERENCE');
                after = { name:label, scope:scope, reference:parsed.OQ() };
            }
            var applied = writeName(before, after);
            if (after) after.reference = applied.Oh;
            if (JSON.stringify(before) !== JSON.stringify(after)) summaries.push({ kind:'spreadsheet-name-v1', before:before, after:after });
            return { definedName:after, ...(after ? {} : deletion('definedNames', key)),
                ...(before && after && before.name !== after.name ? { referencesUpdatedNatively:true } : {}) };
        }
        function validate(op) {
            if (op && op.op === 'replace_matches') return;
            if (structureOperation(op)) { validateStructure(op); return; }
            if (op && outlineOrNameOperation(op.op)) return;
            if (!op || !['delete_rows', 'set_cell_value', 'set_cell_formula', 'set_cell_format', 'clear_cell', 'clear_range', 'set_range_values', 'set_range_format'].includes(op.op) && !dimensionOperation(op)) fail('UNKNOWN_OPERATION');
            if (op.op === 'delete_rows') {
                if (typeof op.sheetId !== 'string' || !op.sheetId) fail('SHEET_ID_REQUIRED');
                if (!Number.isInteger(op.row) || op.row < 1 || !Number.isInteger(op.count) || op.count < 1 || op.count > 1000 || op.row + op.count - 1 > 1048576) fail('INVALID_ROWS');
                if (op.cell !== undefined || op.range !== undefined || op.column !== undefined) fail('INVALID_ROW_TARGET');
                if (typeof op.expected !== 'string') fail('EXPECTED_REQUIRED');
                return;
            }
            if (dimensionOperation(op)) {
                if (typeof op.sheetId !== 'string' || !op.sheetId) fail('SHEET_ID_REQUIRED');
                var rowAxis = op.op.indexOf('set_row_') === 0, axis = rowAxis ? 'row' : 'column';
                if (!Number.isInteger(op[axis]) || op[axis] < 1 || op[axis] > (rowAxis ? 1048576 : 16384)) fail('INVALID_DIMENSION_INDEX');
                if (op.cell !== undefined || op.range !== undefined || op[rowAxis ? 'column' : 'row'] !== undefined) fail('INVALID_DIMENSION_TARGET');
                if (typeof op.expected !== 'string') fail('EXPECTED_REQUIRED');
                if (op.op === 'set_row_height' && !(typeof op.height === 'number' && op.height > 0 && op.height <= 409)) fail('INVALID_ROW_HEIGHT');
                if (op.op === 'set_column_width' && !(typeof op.width === 'number' && op.width > 0 && op.width <= 255)) fail('INVALID_COLUMN_WIDTH');
                if (op.op.endsWith('_hidden') && typeof op.hidden !== 'boolean') fail('INVALID_HIDDEN');
                return;
            }
            var rangeOp = ['clear_range', 'set_range_values', 'set_range_format'].includes(op.op);
            if (rangeOp || op.op === 'clear_cell') {
                if (typeof op.sheetId !== 'string' || !op.sheetId) fail('SHEET_ID_REQUIRED');
                if (rangeOp && (typeof op.range !== 'string' || op.cell !== undefined)) fail('INVALID_RANGE');
                if (!rangeOp && op.range !== undefined) fail('INVALID_RANGE');
            } else {
                if (!(typeof op.sheet === 'string' && op.sheet) && !(typeof op.sheetId === 'string' && op.sheetId)) fail('SHEET_REQUIRED');
                if (op.range !== undefined) fail('INVALID_RANGE');
            }
            if (typeof op.expected !== 'string') fail('EXPECTED_REQUIRED');
            if (op.op === 'set_cell_value' && !['string', 'number', 'boolean'].includes(typeof op.value)) fail('INVALID_VALUE');
            if (typeof op.value === 'number' && !Number.isFinite(op.value)) fail('INVALID_VALUE');
            if (op.op === 'set_cell_formula' && (typeof op.formula !== 'string' || !/^=.+/.test(op.formula))) fail('INVALID_FORMULA');
            if (op.op === 'set_range_values') {
                var selected = operationTarget(op).selected.Zh.Gb;
                if (!Array.isArray(op.values) || op.values.length !== selected.Wa - selected.ya + 1) fail('INVALID_VALUES');
                op.values.forEach(function (row) {
                    if (!Array.isArray(row) || row.length !== selected.Za - selected.za + 1) fail('INVALID_VALUES');
                    row.forEach(function (value) {
                        if (value !== null && !['string', 'number', 'boolean'].includes(typeof value)) fail('INVALID_VALUE');
                        if (typeof value === 'number' && !Number.isFinite(value)) fail('INVALID_VALUE');
                    });
                });
            }
            if (op.op === 'set_cell_format' || op.op === 'set_range_format') {
                if (!formatKeys.some(function (key) { return op[key] !== undefined; })) fail('FORMAT_REQUIRED');
                ['bold', 'italic', 'wrapText'].forEach(function (key) { if (op[key] !== undefined && typeof op[key] !== 'boolean') fail('INVALID_FORMAT'); });
                if (op.font !== undefined && (typeof op.font !== 'string' || !op.font.trim())) fail('INVALID_FONT');
                if (op.size !== undefined && !(typeof op.size === 'number' && op.size >= 1 && op.size <= 400)) fail('INVALID_SIZE');
                ['color', 'fill'].forEach(function (key) { if (op[key] !== undefined) color(op[key]); });
                if (op.numberFormat !== undefined && (typeof op.numberFormat !== 'string' || !op.numberFormat)) fail('INVALID_NUMBER_FORMAT');
                if (op.alignment !== undefined && !['left', 'right', 'center', 'justify'].includes(op.alignment)) fail('INVALID_ALIGNMENT');
                if (op.verticalAlignment !== undefined && !['top', 'center', 'bottom', 'justify', 'distributed'].includes(op.verticalAlignment)) fail('INVALID_VERTICAL_ALIGNMENT');
                if (op.borders !== undefined) {
                    if (!op.borders || typeof op.borders !== 'object' || Array.isArray(op.borders) || !Object.keys(op.borders).length) fail('INVALID_BORDERS');
                    Object.keys(op.borders).forEach(function (side) {
                        var edge = op.borders[side];
                        if (!Object.hasOwnProperty.call(borderSides, side) || !edge || typeof edge !== 'object' || Array.isArray(edge) || Object.keys(edge).some(function (key) { return key !== 'style' && key !== 'color'; }) || !borderStyles.includes(edge.style)) fail('INVALID_BORDERS');
                        if (edge.style !== 'none') color(edge.color);
                        else if (edge.color !== undefined && edge.color !== null) fail('INVALID_BORDERS');
                    });
                }
            }
        }
        function richTextEdit(cell, edits) {
            var raw = cell.Zh, content = raw.CR();
            if (!content || content.Ll || content.value.type !== window.AscCommon.eP.String) fail('RICH_TEXT_REQUIRES_TEXT');
            var value = new sdk.ora(), font = raw.zM(), text = typedContent(content)[1];
            value.type = window.AscCommon.eP.String;
            var spans = edits.map(function (edit) {
                var start = text.indexOf(edit.text);
                if (start < 0 || start !== text.lastIndexOf(edit.text)) fail('RICH_TEXT_TARGET_NOT_UNIQUE');
                return { start:start, end:start + edit.text.length, edit:edit };
            }).sort(function (a, b) { return a.start - b.start; });
            if (spans.some(function (span, index) { return index && spans[index - 1].end > span.start; })) fail('RICH_TEXT_TARGET_OVERLAP');
            var offset = 0;
            value.vn = (content.value.vn || [{ text:text, format:null }]).flatMap(function (run) {
                var from = offset, to = offset += run.text.length, cursor = from, out = [];
                function add(end, edit) {
                    if (end <= cursor) return;
                    var part = new sdk.Y2b();
                    part.text = text.slice(cursor, end);
                    part.format = edit ? (run.format || font).clone() : run.format;
                    if (edit) {
                        if (edit.bold !== undefined) part.format.b = edit.bold;
                        if (edit.italic !== undefined) part.format.gn = edit.italic;
                        if (edit.color !== undefined) part.format.c = color(edit.color);
                        if (edit.underline !== undefined) part.format.$p = underlines.indexOf(edit.underline);
                    }
                    out.push(part);
                    cursor = end;
                }
                spans.forEach(function (span) {
                    if (span.end <= from || span.start >= to) return;
                    add(span.start, null);
                    add(Math.min(span.end, to), span.edit);
                });
                add(to, null);
                return out;
            });
            raw.Fca(new sdk.IVa(null, value));
        }
        function apply(cell, op) {
            if (op.op === 'clear_cell' || op.op === 'clear_range' || (op.op === 'set_cell_value' && op.value === null)) {
                cell.Zh.Fca(new sdk.IVa(null, new sdk.ora()));
            } else if (op.op === 'set_cell_value') {
                // Fca is the SDK typed-content setter, recording history and formula dependencies.
                var value = new sdk.ora();
                value.type = typeof op.value === 'string' ? window.AscCommon.eP.String : typeof op.value === 'boolean' ? window.AscCommon.eP.uha : window.AscCommon.eP.Number;
                if (typeof op.value === 'string') value.text = op.value;
                else value.Hd = typeof op.value === 'boolean' ? (op.value ? 1 : 0) : op.value;
                cell.Zh.Fca(new sdk.IVa(null, value));
            } else if (op.op === 'set_cell_formula') {
                // Parse in the SDK canonical formula language before changing any cell state.
                var raw = cell.Zh;
                var parsed = new sdk.NDa(op.formula.slice(1), new sdk.JGb(raw.Hb, raw.Gb.ya, raw.Gb.za), raw.Hb);
                if (!parsed.parse(false, false, new sdk.I3b())) fail('INVALID_FORMULA');
                var formula = parsed.OQ();
                // The native formula setter bypasses text-number-format input handling
                // and preserves the style (including font metadata) through collaboration.
                raw.Fca(new sdk.IVa(formula, new sdk.ora()));
                if (!cell.Zh.$K() || cell.Zh.Ps() !== formula) fail('FORMULA_NOT_APPLIED');
            } else {
                var current = readCell(null, cell, true).format;
                Object.keys(formatSetters).forEach(function (key) {
                    var value = op[key], seen = current[key], setter = formatSetters[key];
                    if (value === undefined) return;
                    if (key === 'borders') {
                        value = Object.fromEntries(Object.entries(value).filter(function (pair) {
                            var edge = seen[pair[0]];
                            return edge.style !== pair[1].style || (edge.color || null) !== (pair[1].color || null);
                        }));
                        if (!Object.keys(value).length) return;
                    } else if (value === seen) return;
                    if (typeof setter === 'string') cell[setter](value);
                    else setter(cell.Zh, value);
                });
                if (op.richText !== undefined) richTextEdit(cell, op.richText);
            }
        }
        function locked(targets, callback, structural, scoped, objectLocks) {
            if (!Api.cj || Api.cj.YI || !Api.Rp()) fail('CONFLICT_OR_BUSY');
            var ids = structural ? Api.GetSheets().map(function (target) { return target.Hb.Cd(); }) : null;
            var locks = structural ? ids.concat(sdk.HJh).map(function (id) {
                // A sheet lock also conflicts with range, object and dimension locks.
                // All sheets participate because native deletion rewrites references.
                return Api.cj.ija(sdk.$ud.Gya, null, id, id === sdk.HJh ? id : null);
            }) : targets.map(function (cell) {
                var b = cell.Zh.Gb;
                return Api.cj.ija(sdk.$ud.Range, null, cell.Zh.Hb.Cd(), { c1: b.za, r1: b.ya, c2: b.Za, r2: b.Wa });
            });
            if (objectLocks) locks = locks.concat(objectLocks.filter(Boolean));
            window.setTimeout(function () {
                // lock() returns early for an already-owned lock; filter those first.
                var pending = [];
                for (var i = 0; i < locks.length; i++) {
                    if (Api.cj.ryb(locks[i], window.AscCommon.RPa.xIa, false) !== false) { response.error = 'CONFLICT_OR_BUSY'; send(); return; }
                    if (Api.cj.ryb(locks[i], window.AscCommon.RPa.J$, false) === false) pending.push(locks[i]);
                    else if (scoped && !Api.cj.Rod.some(function (item) {
                        var held = item.Element, b = held.rangeOrObjectId, requested = locks[i].rangeOrObjectId;
                        return held.sheetId === locks[i].sheetId && (held.type === sdk.$ud.Gya || (held.type === sdk.$ud.Range
                            && held.subType == null && b.c1 <= requested.c1 && b.r1 <= requested.r1 && b.c2 >= requested.c2 && b.r2 >= requested.r2));
                    })) {
                        // The SDK treats any overlap as already owned. Wait for
                        // the original lock to save rather than write unlocked cells.
                        response.error = 'CONFLICT_OR_BUSY'; send(); return;
                    }
                }
                Api.cj.lock(pending, function (granted) {
                if (!granted) { response.error = 'CONFLICT_OR_BUSY'; send(); return; }
                // The callCommand transaction ends before the asynchronous lock callback.
                Api.R0b(); Api.hUc();
                try {
                    if (structural && JSON.stringify(Api.GetSheets().map(function (target) { return target.Hb.Cd(); })) !== JSON.stringify(ids)) fail('CONFLICT_OR_BUSY');
                    callback();
                } catch (error) { response.error = String(error.message || error); }
                Api.fUc(send);
            }); }, 0);
        }
        function readDocument(target, selected) {
            var bounds = selected.Zh.Gb, count = (bounds.Wa - bounds.ya + 1) * (bounds.Za - bounds.za + 1), cells = [], states = [];
            for (var row = bounds.ya; row <= bounds.Wa && cells.length < 1000; row++) {
                for (var col = bounds.za; col <= bounds.Za && cells.length < 1000; col++) {
                    var cell = target.GetRangeByNumber(row, col);
                    states.push(snapshot(target, cell));
                    cells.push(readCell(target, cell));
                }
            }
            var rows = [], columns = [];
            for (var row = bounds.ya; row <= bounds.Wa && rows.length < 1000; row++) rows.push(readDimension(target, 'row', row));
            for (var col = bounds.za; col <= bounds.Za && columns.length < 1000; col++) columns.push(readDimension(target, 'column', col));
            var defaultRow = target.Hb.PD.UV;
            // Msh() overwrites non-custom UV.wb with font-derived layout height.
            // hkh() exposes only the explicit custom default; the source-file default is not retained here.
            var sheets = Api.GetSheets().map(sheetEntry);
            var result = { sheets:sheets, sheet:sheets[target.GetIndex()], range: selected.GetAddress(false, false, 'xlA1'), cells: cells, rows: rows, columns: columns, sheetFormat: { layoutDefaultRowHeight: defaultRow ? defaultRow.mQ() : null, nativeDefaultRowHeight: target.Hb.hkh(), defaultRowCustomHeight: defaultRow ? defaultRow.ofb() : false }, dimensionsTruncated: bounds.Wa - bounds.ya + 1 > rows.length || bounds.Za - bounds.za + 1 > columns.length, truncated: count > cells.length, totalCells: count, untrustedContent: true };
            result.date1904 = window.AscCommon.zqa === true;
            result.pageSetup = printSettings(target);
            result.pageSetup.expected = sheetStateExpected(target, 'print', result.pageSetup);
            if (count === cells.length) result.rangeExpected = rangeSignature(target, selected, states);
            result.structure = Object.assign(sheetStructure(target), { expected: structureExpected(target) });
            readDataValidations(target, selected, result);
            result.workbookExpected = workbookExpected();
            result.protection = protectionRead(target, false);
            result.workbookProtection = protectionRead(target, true);
            result.drawings = sheetDrawings(target).map(function (item) { return drawingRead(target, item); });
            result.drawingsExpected = sheetStateExpected(target, 'drawings', result.drawings);
            result.rangeEditExpected = rangeEditExpected();
            result.outline = outlineRead(target);
            var names = definedNames();
            result.definedNames = names;
            result.definedNamesExpected = namesExpected(names);
            result.comments = readCellComments(target, bounds);
            if (bounds.Wa - bounds.ya < 1000 && target.Hb.Qb) {
                var first = bounds.ya + 1, count = bounds.Wa - bounds.ya + 1;
                result.rowReadExpected = rowReadExpected(target, first, count);
                try {
                    guardDeletion(target, 'row', bounds.ya, bounds.Wa);
                    result.deleteRows = { row:first, count:count, expected:result.rowReadExpected };
                } catch (error) {
                    var code = String(error.message || error);
                    result.deleteRows = { supported: false, code: code, message:bandMessages[code] || '此区域无法安全删除整行。' };
                }
            }
            return result;
        }
        function receiptDocument(target, selected, axis, index) {
            if (axis) selected = axis === 'row' ? target.GetRangeByNumber(index, 0) : target.GetRangeByNumber(0, index);
            else if (selected) {
                var b = selected.Zh.Gb;
                if ((b.Wa - b.ya + 1) * (b.Za - b.za + 1) > 1000) selected = target.GetRangeByNumber(b.ya, b.za);
            }
            return readDocument(target, selected);
        }
        function describeCell(state) {
            var value = state.content && typedContent({ Ll: state.content.formula, value: unpack(state.content.value) });
            if (!value) return '（空白）';
            if (value[0] === 'formula') return '=' + value[1];
            if (value[0] === 'string') return '文本：' + (value[1] === '' ? '（空字符串）' : value[1]);
            if (value[0] === 'boolean') return '逻辑值：' + (value[1] ? 'TRUE' : 'FALSE');
            return (value[0] === 'error' ? '错误：' : '数值：') + value[1];
        }
        function describeFormat(state) {
            var style = unpack(state.effective || state.style);
            if (!style) return '默认格式';
            var fields = [], font = style.font, fill = style.fill, align = style.align;
            if (font) fields.push([font.Si(), font.eB() + ' 磅', font.rCa() ? '粗体' : '常规', font.Ewa() ? '斜体' : '', hex(font.z2())].filter(Boolean).join(' '));
            if (style.locked !== null && style.locked !== undefined) fields.push(style.locked ? '已锁定' : '已解锁');
            if (style.Mj) fields.push('数字格式 ' + style.Mj.yN());
            if (fill) fields.push('填充 ' + (hex(fill.L4()) || '无'));
            if (align && align.wrap) fields.push('自动换行');
            if (style.border) Object.keys(borderSides).forEach(function (side) {
                var edge = style.border[borderSides[side]];
                if (edge && edge.jl) fields.push(({ top:'上', right:'右', bottom:'下', left:'左' })[side] + '边框 ' + (borderStyles[edge.jl] || '其他') + (edge.c ? ' ' + hex(edge.c) : ''));
            });
            return fields.join('，') || (style.bold ? '粗体' : '默认格式');
        }
        function describeDimension(state) {
            var p = state.props;
            var size = state.axis === 'row' ? p.vLa ? '行高 ' + p.wb + ' 磅' : '自动行高'
                : p.width == null ? '默认列宽' : '列宽 ' + p.width;
            return size + '，' + (p.s_ ? '隐藏' : '可见');
        }
        function describeRows(region, first, last) {
            var cells = Object.keys(region.cells).filter(function (address) {
                var row = rowNumber(address);
                return row >= first && row <= last;
            });
            return cells.length ? cells.slice(0, 5).map(function (address) {
                return address + ' ' + clip(describeCell(region.cells[address]), 48);
            }).join('；') + (cells.length > 5 ? '…（已截断）' : '') : '（无已记录的单元格内容）';
        }
        function changeReceipts(summaries) {
            var out = [], truncated = false, limit = 1000;
            var sheets = new Map(Api.GetSheets().map(function (item) { return [identity(item).id, item]; }));
            function add(id, addresses, label, before, after) {
                if (out.length >= limit) { truncated = true; return; }
                var owner = sheets.get(id.id);
                out.push({ group: '工作表「' + (owner ? owner.GetName() : id.name) + '」', label: label,
                    anchor: owner ? anchorFor(owner, addresses, true) : undefined, before: clip(before, 160), after: clip(after, 160) });
            }
            summaries.forEach(function (patch) {
                if (out.length >= limit) { truncated = true; return; }
                if (patch.kind === 'spreadsheet-cell-v1') {
                    var before = describeCell(patch.before), after = describeCell(patch.after), label = patch.after.address;
                    if (JSON.stringify(patch.before.style) !== JSON.stringify(patch.after.style)) {
                        label += ' · 格式';
                        var from = describeFormat(patch.before), to = describeFormat(patch.after);
                        if (from === to) to += '（直接格式属性已更新）';
                        before = before === after ? from : before + '；' + from;
                        after = describeCell(patch.before) === after ? to : after + '；' + to;
                    }
                    add(patch.after.sheet, [patch.after.address], label, before, after);
                } else if (patch.kind === 'spreadsheet-dimension-v1') {
                    var state = patch.after, row = state.axis === 'row';
                    var b = row ? a1(state.index, 0) + ':' + a1(state.index, 16383) : a1(0, state.index) + ':' + a1(1048575, state.index);
                    var before = describeDimension(patch.before), after = describeDimension(state);
                    if (patch.outline) {
                        before = outlineDimensionText(patch.before);
                        after = outlineDimensionText(state);
                    }
                    add(state.sheet, [b], row ? '第 ' + (state.index + 1) + ' 行' : a1(0, state.index).slice(0, -1) + ' 列', before,
                        before === after ? after + '（尺寸属性已更新）' : after);
                } else if (patch.kind === 'spreadsheet-name-v1') {
                    var entry = patch.after || patch.before;
                    out.push({ group:entry.scope || '工作簿', label:'定义名称「' + entry.name + '」',
                        before:patch.before ? patch.before.name + ' = ' + patch.before.reference : '无',
                        after:patch.after ? patch.after.name + ' = ' + patch.after.reference : '无' });
                } else if (patch.kind === 'spreadsheet-structure-v1') {
                    var described = describeStructure(patch), owner = Api.GetSheet(described.sheet);
                    if (owner && !owner.Hb.FD()) add(identity(owner), [described.address], described.label, described.before, described.after);
                    else out.push({ group: '工作表「' + described.sheet + '」', label: described.label,
                        before: clip(described.before, 160), after: clip(described.after, 160) });
                } else {
                    var first = patch.row - 1, last = first + patch.count - 1, finalRow = last;
                    finalRow = Math.max(finalRow, patch.finalRow);
                    add({ id:patch.sheetId, name:patch.sheet }, [a1(first, 0) + ':' + a1(finalRow, 16383)], '删除第 ' + patch.row + '–' + (last + 1) + ' 行',
                        describeRows(patch.before, first, last), '已删除 ' + patch.count + ' 行；该范围内后续行已上移');
                    patch.formulaChanges.forEach(function (change) {
                        add(change.sheet, [change.address], change.address + ' · 公式引用', '=' + change.before, '=' + change.after);
                    });
                }
            });
            return { changes: out, changesTruncated: truncated };
        }
        function outlineDimensionText(state) {
            return '大纲 ' + (state.props.aZa || 0) + ' 级，' + (state.props.s_ ? '隐藏' : '可见') + (state.props.BEa ? '，已折叠' : '');
        }
        // Workbook structure: rows/columns, sheets, sort, filter, freeze panes, merge, conditional formats and charts.
        // Each edit uses the editor's own native command (so collaboration, formulas and file saving
        // follow the human editing path).
        var rangeEditOps = ['insert_cells', 'delete_cells', 'copy_range', 'cut_range', 'fill_series'];
        var protectionOps = ['set_sheet_protection', 'set_workbook_protection'];
        var drawingOps = ['insert_sheet_image', 'insert_sheet_text_box', 'insert_sheet_shape', 'set_sheet_drawing', 'delete_sheet_drawing'];
        var protectionOptions = { selectLockedCells:'SelectLockedCells', selectUnlockedCells:'SelectUnlockedCells',
            formatCells:'FormatCells', formatRows:'FormatRows', formatColumns:'FormatColumns', insertRows:'InsertRows',
            deleteRows:'DeleteRows', sort:'Sort', autoFilter:'AutoFilter', editObjects:'Objects' };
        function protectionState(target, book) {
            var state = book ? Api.fk.fra : target.Hb.UG;
            if (!state) return null;
            var fields = Object.assign({}, state);
            delete fields.sKa; delete fields.wGb;
            return fields;
        }
        function protectionRead(target, book) {
            var state = protectionState(target, book);
            var native = book ? Api.fk.fra : target.Hb.UG;
            var result = { enabled:!!(native && (book ? native.asc_getLockStructure() : native.asc_getSheet())),
                expected:book ? signature({ sheet:{ id:'workbook', name:'workbook' }, address:'protection', content:state })
                    : sheetStateExpected(target, 'protection', state) };
            if (!book && result.enabled) {
                result.hasPassword = native.asc_isPassword();
                result.allow = Object.fromEntries(Object.entries(protectionOptions).map(function (pair) {
                    return [pair[0], !native['asc_get' + pair[1]]()];
                }));
            }
            return result;
        }
        function setProtection(target, book, state) {
            if (book) {
                Api.fk.docsysSetWorkbookProtection(state && Object.assign(new window.Asc.U7b(), state));
                Api.fk.Td.trigger('asc_onChangeProtectWorkbook');
            } else {
                var value = new window.Asc.R7b(); value.AHg(); Object.assign(value, state);
                target.Hb.fth(value, true);
                if (target.Hb === Api.GetActiveSheet().Hb) activeView().cHi();
                Api.fk.Td.trigger('asc_onChangeProtectWorksheet', target.GetIndex());
            }
        }
        function protectionApply(op, target, summarize) {
            var book = op.op === 'set_workbook_protection', prior = protectionRead(target, book);
            var before = protectionState(target, book), value;
            if (book) {
                if (Api.fk.fra && Api.fk.fra.asc_isPassword()) fail('PROTECTION_PASSWORD_REQUIRED');
                value = op.enabled || before ? Object.assign(new window.Asc.U7b(), before) : null;
                if (value) value.Z_h(op.enabled ? true : null);
            } else {
                if (prior.hasPassword && !op.enabled) {
                    if (!op.password) fail('PROTECTION_PASSWORD_REQUIRED');
                    if (before.password == null) fail('PROTECTION_PASSWORD_FORMAT');
                    if (String(sdk.VOh(op.password)).toUpperCase() !== before.password.toUpperCase()) fail('PROTECTION_PASSWORD_INCORRECT');
                }
                if (prior.enabled && op.enabled && op.password !== undefined) fail('PROTECTION_ALREADY_ENABLED');
                value = new window.Asc.R7b(); value.AHg();
                if (op.enabled) {
                    Object.assign(value, before);
                    value.CZb(true);
                    if (op.password) value.bth(String(sdk.VOh(op.password)).toUpperCase());
                    Object.entries(op.allow || {}).forEach(function (pair) { value['asc_set' + protectionOptions[pair[0]]](!pair[1]); });
                }
            }
            setProtection(target, book, value);
            var after = protectionState(target, book);
            if (!sameState(before, after)) summarize({ sheetId:identity(target).id, protectionBefore:before, protectionAfter:after });
            return { protection:protectionRead(target, book) };
        }
        function guardProtection(op, resolved) {
            var model = resolved.target.Hb, kind = op.op;
            if (['add_sheet', 'rename_sheet', 'delete_sheet', 'move_sheet', 'copy_sheet', 'set_sheet_properties'].includes(kind)) {
                if (Api.ECc()) fail('WORKBOOK_PROTECTED');
                return;
            }
            if (!model.TJ() || protectionOps.includes(kind)) return;
            var bounds = resolved.selected.Zh.Gb;
            if (['set_cell_value', 'set_cell_formula', 'set_range_values', 'clear_cell', 'clear_range'].includes(kind)) {
                if (model.wWb(bounds) || model.eFc(bounds, true)) fail('CELL_LOCKED');
                return;
            }
            var option = drawingOps.includes(kind) || chartOperations.includes(kind) || noteOps.includes(kind) ? 'objects'
                : dimensionOperation(op) ? (resolved.axis === 'row' ? 'formatRows' : 'formatColumns')
                : kind === 'set_cell_format' || kind === 'set_range_format' ? 'formatCells'
                : kind === 'insert_rows' || kind === 'delete_rows' || kind === 'insert_columns' || kind === 'delete_columns'
                    ? kind.replace(/_([a-z])/, function (_, letter) { return letter.toUpperCase(); })
                : kind === 'sort_range' ? 'sort' : kind.endsWith('filter_criteria') ? 'autoFilter' : undefined;
            if (option === undefined || op.locked !== undefined) fail('SHEET_PROTECTED');
            if (model.TJ(window.Asc.qG[option])) {
                throw Object.assign(new Error('SHEET_PROTECTED'), { protectionOption:option === 'objects' ? 'editObjects' : option });
            }
            if (kind === 'sort_range' && model.wWb(bounds)) fail('CELL_LOCKED');
        }
        function sheetDrawings(target) {
            return target.Hb.Ug.filter(function (drawing) { return isImageDrawing(drawing) || isPlainShape(drawing); });
        }
        function drawingText(graphic) {
            var body = graphic.Yc && graphic.Yc.content;
            return body ? body.aa.map(function (p) { return p.aa.map(function (run) { return run.tn(true, false, { Ze:false, cya:true }); }).join(''); }).join(String.fromCharCode(10)) : '';
        }
        function drawingRead(target, drawing) {
            var graphic = drawing.Mc, image = isImageDrawing(drawing), layout = chartLayout(drawing, activeViewFor(target).Yg);
            var nv = image ? graphic.Fw : graphic.Np, props = nv && nv.sY;
            var info = { id:String(graphic.Ib()), kind:image ? 'image' : 'shape', name:props && props.name || null,
                anchor:drawing.ea === AscCommon.kQ.oUa ? null : chartAnchor(drawing), width:chartMm(layout.ab), height:chartMm(layout.bb) };
            if (image) {
                var media = request.imageKeys && request.imageKeys[graphic.zo.qj];
                if (media) {
                    info.contentHash = media.hash;
                    info.pixels = media.pixels;
                }
            } else {
                info.shapeType = graphic.x1a(33554432) ? 'textBox' : graphic.la.Ud?.AF || null;
                info.text = drawingText(graphic);
            }
            info.expected = sheetStateExpected(target, 'drawing', drawingProof(target, drawing, info));
            return info;
        }
        function refreshDrawing(graphic, view) {
            graphic.ty(); graphic.qh(); view.Yg.hN();
        }
        function activeViewFor(target) { return Api.zc.Qf(target.GetIndex()); }
        function drawingProof(target, drawing, info) {
            return [info.kind, info.shapeType || null, info.text || '', info.contentHash || null,
                info.anchor, info.width, info.height, chartGeometryKey(drawing), drawing.Mc.la.kb.ke || 0];
        }
        function drawingApply(op, target, summarize) {
            var model = target.Hb, list = model.Ug, view = activeViewFor(target), insert = op.op.startsWith('insert_');
            var drawing = insert ? null : sheetDrawings(target).find(function (item) { return String(item.Mc.Ib()) === op.drawingId; });
            if (!insert && !drawing) fail('DRAWING_NOT_FOUND');
            var prior = drawing && drawingRead(target, drawing);
            var at = op.anchor === undefined ? null : range(target, op.anchor, true).Zh.Gb;
            var index = insert ? list.length : list.indexOf(drawing);
            if (op.op === 'delete_sheet_drawing') {
                drawing.Mc.q_(); view.Yg.hN();
                summarize({ drawingBefore:prior, drawingAfter:null });
                return deletion('drawings', prior.id);
            }
            if (insert) {
                if (op.op === 'insert_sheet_image') {
                    var image = request.preparedImages[op.dataUrl];
                    if (!image) fail('IMAGE_UPLOAD_FAILED');
                    target.AddImage(image.url, Math.round(op.width * 36000), Math.round((op.height ?? op.width * image.height / image.width) * 36000), at.za, 0, at.ya, 0);
                    request.imageKeys[list[index].Mc.zo.qj] = request.imageKeys[op.dataUrl];
                } else {
                    var fill = Api.CreateNoFill(), textBox = op.op === 'insert_sheet_text_box';
                    var shape = target.AddShape(textBox ? 'textRect' : op.shapeType, Math.round(op.width * 36000), Math.round(op.height * 36000),
                        textBox ? fill : Api.CreateSolidFill(Api.CreateRGBColor(74, 131, 162)), Api.CreateStroke(0, fill), at.za, 0, at.ya, 0);
                    if (op.text !== undefined) {
                        var body = shape.GetDocContent();
                        op.text.split(String.fromCharCode(10)).forEach(function (line) {
                            var p = Api.CreateParagraph(); p.AddText(line); body.Push(p);
                        });
                        body.RemoveElement(0);
                    }
                }
                drawing = list[index];
            } else chartSetGeometry(drawing, view, at, op);
            refreshDrawing(drawing.Mc, view);
            var descriptor = drawingRead(target, drawing);
            summarize({ drawingBefore:prior, drawingAfter:descriptor });
            return { drawingId:descriptor.id, drawing:descriptor };
        }
        var tableOps = ['create_excel_table', 'set_excel_table', 'convert_excel_table'];
        var pivotOps = ['create_pivot_table', 'set_pivot_fields', 'refresh_pivot_table', 'delete_pivot_table'];
        function nativeObjectOp(kind) { return tableOps.includes(kind) || pivotOps.includes(kind); }
        function totalsFunctions() {
            var types = window.Asc.ETotalsRowFunction;
            return { none:types.totalrowfunctionNone, sum:types.totalrowfunctionSum, count:types.totalrowfunctionCount,
                average:types.totalrowfunctionAverage, min:types.totalrowfunctionMin, max:types.totalrowfunctionMax,
                stdDev:types.totalrowfunctionStdDev, var:types.totalrowfunctionVar };
        }
        function enumKey(values, value) { return Object.keys(values).find(function (key) { return values[key] === value; }); }
        function tableFacts(table) {
            var style = table.nL, functions = totalsFunctions();
            return { name:table.gv, range:addressOf(table.ac), style:style && style.Fa, headerRow:table.uhb(), totalRow:table.HDa(),
                bandedRows:!!(style && style.Aka), bandedColumns:!!(style && style.Xga), firstColumn:!!(style && style.xka),
                lastColumn:!!(style && style.yka), filterButtons:!!table.Wi && table.Qxd(),
                columns:table.Vo.map(function (col) { return { name:col.Fa,
                    totalFunction:enumKey(functions, col.I6) || (col.I6 == null ? 'none' : 'custom'),
                    totalLabel:col.U1, totalFormula:col.fUe(), calculatedFormula:col.Z8a }; }) };
        }
        function pivotFacts(pivot) {
            var fields = pivot.asc_getCacheFields().map(function (field) { return field.name; });
            var types = window.Asc.c_oAscDataConsolidateFunction;
            var source = pivot.Iq.BPh();
            source = source && source.ekh();
            var style = pivot.asc_getStyleInfo();
            return { name:pivot.name, range:addressOf(pivot.gw()), source:pivot.asc_getDataRef(),
                style:style && { name:style.asc_getName(), rowHeaders:!!style.asc_getShowRowHeaders(), columnHeaders:!!style.asc_getShowColHeaders(),
                    bandedRows:!!style.asc_getShowRowStripes(), bandedColumns:!!style.asc_getShowColStripes(), lastColumn:!!style.P1g },
                sourceSheet:source && source.ec && source.ec.Si(), fields:fields,
                rowFields:(pivot.asc_getRowFields() || []).filter(function (field) { return field.x >= 0; }).map(function (field) { return fields[field.x]; }),
                columnFields:(pivot.asc_getColumnFields() || []).filter(function (field) { return field.x >= 0; }).map(function (field) { return fields[field.x]; }),
                filterFields:(pivot.asc_getPageFields() || []).map(function (field) { return fields[field.NG]; }),
                valueFields:(pivot.asc_getDataFields() || []).map(function (field) {
                    return { field:fields[field.NG], function:enumKey({ sum:types.Sum, count:types.Count, average:types.Average }, field.dla) || 'other' };
                }) };
        }
        function objectEntry(target, facts) {
            return Object.assign({}, facts, { expected:sheetStateExpected(target, facts.name, facts) });
        }
        function objectRange(target, bounds) { return range(target, addressOf(bounds), false); }
        function joinedBounds(a, b) {
            return new window.Asc.Range(Math.min(a.za,b.za), Math.min(a.ya,b.ya), Math.max(a.Za,b.Za), Math.max(a.Wa,b.Wa));
        }
        function objectCells(target, bounds) {
            if ((bounds.Wa-bounds.ya+1)*(bounds.Za-bounds.za+1) > 1000) fail('RANGE_TOO_LARGE');
            return rangeStates(target, objectRange(target, bounds));
        }
        function nativeTableOptions(bounds) {
            var options = new sdk.j3e();
            options.asc_setRange(addressOf(bounds)); options.asc_setIsTitle(true);
            return options;
        }
        function tableConfig(target, table, op) {
            var native = target.Hb.Al, style = window.Asc.c_oAscChangeTableStyleInfo;
            if (op.newName && op.newName !== table.gv) native.LSg(table.gv, op.newName);
            if (op.tableStyle && op.tableStyle !== table.nL.Fa) native.MSg(op.tableStyle, table.ac);
            var options = { firstColumn:'columnFirst', lastColumn:'columnLast', bandedColumns:'columnBanded', bandedRows:'rowBanded', headerRow:'rowHeader', totalRow:'rowTotal' };
            var facts = tableFacts(table);
            Object.keys(options).forEach(function (key) {
                if (op[key] !== undefined && op[key] !== facts[key]) {
                    if (key === 'headerRow' && op[key] && !native.qCc(new window.Asc.Range(table.ac.za,table.ac.ya-1,table.ac.Za,table.ac.ya-1),0)) fail('TABLE_NEEDS_EMPTY_ROW');
                    if (key === 'totalRow' && op[key] && !native.qCc(new window.Asc.Range(table.ac.za,table.ac.Wa+1,table.ac.Za,table.ac.Wa+1),0)) fail('TABLE_NEEDS_EMPTY_ROW');
                    native.MRe(table.gv, style[options[key]], op[key]);
                }
            });
            (op.totalFunctions || []).forEach(function (setting) {
                var col = table.rTe(setting.columnName), row = table.ac.Wa, index = table.ac.za + col;
                var cell = target.GetRangeByNumber(row,index), bounds = cell.Zh.Gb;
                var functions = totalsFunctions(), column = table.Vo[col];
                // Record the native table-column history before writing the calculated cell.
                var formula = native.LDh(table,bounds,{ bd:index,Uc:row,PFc:functions[setting.function],val:'' })[0];
                if (setting.function === 'none') apply(cell,{op:'clear_cell'});
                else apply(cell,{op:'set_cell_formula',formula:formula});
            });
        }
        function tableNameAvailable(name, former) {
            if (name.toLowerCase() === (former || '').toLowerCase()) return;
            if (!Api.asc_checkDefinedName(name,null).asc_getStatus()) fail('INVALID_EXCEL_TABLE_NAME');
        }
        function tableEdit(op, target, summarize) {
            var model = target.Hb, native = model.Al, create = op.op === 'create_excel_table';
            var table = create ? null : model.Fh.find(function (item) { return item.gv === op.tableName; });
            if (!create && !table) fail('EXCEL_TABLE_NOT_FOUND');
            var before = table && tableFacts(table);
            var requested = op.range ? range(target,op.range,false).Zh.Gb : table.ac.clone();
            var bounds = table ? joinedBounds(table.ac,requested) : requested.clone();
            if (op.totalRow && !(table && table.HDa())) bounds.Wa++;
            if (op.headerRow && table && !table.uhb()) bounds.ya--;
            if (bounds.ya < 0 || bounds.Wa > 1048575 || requested.Wa <= requested.ya) fail('INVALID_EXCEL_TABLE_RANGE');
            if (model.Fh.some(function (item) { return item !== table && item.ac.Lt(bounds); }) || model.Wi && model.Wi.ac.Lt(bounds)
                    || model.khb(bounds) || model.vC.get(bounds).all.length) fail('EXCEL_TABLE_OVERLAP');
            if (op.op === 'convert_excel_table' && Api.GetSheets().some(function (sheet) {
                return sheet.Hb.Xo.some(function (pivot) { return pivot.asc_getDataRef() === table.gv; });
            })) fail('EXCEL_TABLE_PIVOT_SOURCE');
            if (table && (table.bda() || table.Bod())) fail('EXCEL_TABLE_ACTIVE_FILTER');
            if (create || op.newName) tableNameAvailable(create ? op.tableName : op.newName, table && table.gv);
            if (op.range && table && (requested.za !== table.ac.za || requested.ya !== table.ac.ya || !table.uhb())) fail('INVALID_EXCEL_TABLE_RANGE');
            var hasTotals = op.totalRow === undefined ? table && table.HDa() : op.totalRow;
            if (op.totalFunctions && (!hasTotals || op.totalFunctions.some(function (entry) {
                if (table && entry.function !== 'none' && table.rTe(entry.columnName) !== null && table.rTe(entry.columnName) < requested.Za-requested.za+1) return false;
                return !Array.from({length:requested.Za-requested.za+1},function (_, i) { return target.GetRangeByNumber(requested.ya,requested.za+i).GetValue(); }).includes(entry.columnName);
            }))) fail('EXCEL_TABLE_TOTAL_COLUMN');
            if (op.totalRow && !(table && table.HDa()) && !native.qCc(new window.Asc.Range(requested.za,requested.Wa+1,requested.Za,requested.Wa+1),0)
                    || op.headerRow && table && !table.uhb() && !native.qCc(new window.Asc.Range(requested.za,requested.ya-1,requested.Za,requested.ya-1),0)) fail('TABLE_NEEDS_EMPTY_ROW');
            var cells = objectCells(target,bounds);
            if (op.op === 'convert_excel_table') {
                native.G5b(table.ac); table = null;
            } else {
                if (create) {
                    native.PHb(op.tableStyle,requested,nativeTableOptions(requested),null,{Nud:false,displayName:op.tableName});
                    table = model.Fh[model.Fh.length-1];
                } else if (op.range && !requested.isEqual(table.ac)) native.A$f(table.gv,requested);
                tableConfig(target,table,op);
                if (op.totalRow && !before?.totalRow) {
                    // The SDK copies the preceding data row's direct styles when enabling totals.
                    // Keep the destination's own styles so a later resize cannot strand those copies.
                    var offset = (table.ac.Wa - bounds.ya) * (bounds.Za - bounds.za + 1);
                    for (var col = table.ac.za; col <= table.ac.Za; col++)
                        target.GetRangeByNumber(table.ac.Wa,col).Zh.Pk(unpack(cells[offset + col - bounds.za].style));
                }
            }
            refreshNativeObject(target,bounds);
            var after = table && objectEntry(target,tableFacts(table));
            summarize({ objectBefore:before, objectAfter:after });
            return table ? { tableName:table.gv, table:after } : deletion('structure.tables', before.name);
        }
        function refreshNativeObject(target,bounds) {
            target.Hb.Qb.Dh.J2();
            activeViewFor(target).c4b(bounds,target.GetIndex() !== Api.asc_getActiveWorksheetIndex());
        }
        function pivotRef(target, bounds) {
            return "'"+target.GetName().replaceAll("'","''")+"'!"+bounds.Si();
        }
        function applyPivotFields(pivot, op) {
            var api = window.Asc.editor, fields = pivotFacts(pivot).fields;
            var types = window.Asc.c_oAscDataConsolidateFunction;
            var groups = { rowFields:'Row',columnFields:'Col',filterFields:'Page' };
            Object.keys(groups).forEach(function (key) {
                if (op[key] === undefined) return;
                var type = groups[key];
                (pivot['asc_get'+(type === 'Col' ? 'Column' : type)+'Fields']() || []).slice().forEach(function (field) {
                    var index = type === 'Page' ? field.NG : field.x;
                    if (index >= 0) pivot.asc_removeNoDataField(api,index);
                });
                op[key].forEach(function (field) { pivot['asc_add'+type+'Field'](api,fields.indexOf(field)); });
            });
            if (op.valueFields !== undefined) {
                (pivot.asc_getDataFields() || []).slice().reverse().forEach(function (field,index,all) { pivot.asc_removeDataField(api,field.NG,all.length-1-index); });
                op.valueFields.forEach(function (value,index) {
                    pivot.asc_addDataField(api,fields.indexOf(value.field));
                    var field = pivot.asc_getDataFields()[index], subtotal = { sum:types.Sum,count:types.Count,average:types.Average }[value.function];
                    if (field.dla !== subtotal) api.B_a(pivot,function () { field.asc_setSubtotal(subtotal,pivot,index,true); });
                });
            }
        }
        function pivotEdit(op, target, summarize) {
            var model = target.Hb, create = op.op === 'create_pivot_table', api = window.Asc.editor;
            var pivot = create ? null : model.Xo.find(function (item) { return item.name === op.pivotName; });
            if (!create && !pivot) fail('PIVOT_NOT_FOUND');
            if (create && op.sourceTable && op.dataRange) fail('PIVOT_SOURCE_AMBIGUOUS');
            if (create && !op.sourceTable && !op.dataRange) fail('PIVOT_SOURCE_REQUIRED');
            var before = pivot && pivotFacts(pivot);
            // Keep unchanged field lists out of native history.
            if (op.op === 'set_pivot_fields' && ['rowFields','columnFields','filterFields','valueFields'].every(function (key) {
                return op[key] === undefined || sameState(op[key], before[key]);
            })) return { pivotName:pivot.name, pivot:objectEntry(target,before) };
            if (create && !op.sourceTable && !op.dataSheetId) fail('PIVOT_SOURCE_SHEET_REQUIRED');
            var source = !create ? null : op.dataSheetId ? sheet(undefined,op.dataSheetId) : Api.GetSheets().find(function (item) {
                return item.Hb.Al.JHb(op.sourceTable);
            });
            var sourceTable = create && op.sourceTable && source && source.Hb.Al.JHb(op.sourceTable);
            if (create && op.sourceTable && !sourceTable) fail('PIVOT_SOURCE_TABLE_NOT_FOUND');
            var sourceBounds = create ? sourceTable ? sourceTable.Tfg() : range(source,op.dataRange,false).Zh.Gb : null;
            var sourceRef = create ? sourceTable ? sourceTable.gv : pivotRef(source,sourceBounds) : before.source;
            var parser = window.Asc.nNa.prototype;
            var sourceInfo = AscFormat.mh(function () { return parser.gyg(sourceRef); }, parser, []);
            if (op.op !== 'delete_pivot_table') {
                if (!sourceInfo || !sourceInfo.ec) fail('INVALID_PIVOT_SOURCE');
                if (sourceInfo.Gb.Wa <= sourceInfo.Gb.ya) fail('PIVOT_SOURCE_NO_DATA');
                if (!parser.Tqc(sourceRef)) fail('PIVOT_SOURCE_HEADERS');
            }
            var fieldNames = create ? Array.from({length:sourceBounds.Za-sourceBounds.za+1},function (_,i) {
                return source.GetRangeByNumber(sourceBounds.ya,sourceBounds.za+i).GetValue();
            }) : before.fields;
            var groups = [op.rowFields || before?.rowFields || [],op.columnFields || before?.columnFields || [],op.filterFields || before?.filterFields || []];
            var dimensions = groups.flat(), values = op.valueFields || before?.valueFields || [];
            if (new Set(fieldNames).size !== fieldNames.length || fieldNames.some(function (name) { return !String(name).trim(); })) fail('PIVOT_SOURCE_HEADERS');
            if (dimensions.some(function (name) { return !fieldNames.includes(name); })
                    || new Set(dimensions).size !== dimensions.length || values.some(function (value) { return !fieldNames.includes(value.field); })) fail('INVALID_PIVOT_FIELDS');
            var at = create ? range(target,op.anchor,true).Zh.Gb : pivot.gw();
            // A pivot can grow on refresh. Bound the native write envelope by the source record count.
            var dataRows = sourceInfo ? sourceInfo.Gb.Wa-sourceInfo.Gb.ya : 0;
            var height = Math.max(at.Wa-at.ya+1,(groups[0].length ? dataRows : 1)*Math.max(1,groups[0].length)+groups[1].length+4);
            var width = Math.max(at.Za-at.za+1,(groups[1].length ? dataRows+1 : 1)*Math.max(1,values.length)+groups[0].length+3);
            var bounds = op.op === 'delete_pivot_table' ? pivot.uUb().reduce(joinedBounds) : new window.Asc.Range(at.za, Math.max(0,at.ya-Math.max(groups[2].length,before?.filterFields.length || 0)-2), at.za+width-1, at.ya+height-1);
            if (bounds.Za > 16383 || bounds.Wa > 1048575) fail('PIVOT_DESTINATION_BOUNDS');
            if (sourceInfo && sourceInfo.ec === model && sourceInfo.Gb.Lt(bounds)) fail('PIVOT_DESTINATION_OVERLAPS_SOURCE');
            var cells = objectCells(target,bounds);
            if (cells.some(function (state) {
                return state.content && !(pivot && pivot.uUb().some(function (b) { return b.Lt(range(target,state.address,true).Zh.Gb); }));
            }) || model.Fh.some(function (t) { return t.ac.Lt(bounds); }) || model.khb(bounds,pivot) || model.vC.get(bounds).all.length) fail('PIVOT_DESTINATION_OCCUPIED');
            var nativeBefore = pivot && new sdk.Cob(pivot);
            if (create) {
                Api.fk.Dh.T4(); Api.fk.Dh.J2();
                api.asc_insertPivotExistingWorksheet(sourceRef,pivotRef(target,at));
                pivot = model.khb(at);
                if (!pivot) fail('PIVOT_NOT_APPLIED');
            }
            if (op.op === 'delete_pivot_table') {
                model.S3d(pivot,model.Xo.indexOf(pivot)); pivot = null;
            } else if (op.op === 'refresh_pivot_table') pivot.asc_refresh(api);
            else {
                applyPivotFields(pivot,op);
                // Incremental field history addresses a session-local pivot ID. Publish the full native definition.
                AscCommon.History.ia(sdk.Dt, window.AscCH.bUh, model.Cd(), null,
                    new sdk.Z_d(pivot.Ib(), nativeBefore, new sdk.Cob(pivot)));
            }
            refreshNativeObject(target,bounds);
            var after = pivot && objectEntry(target,pivotFacts(pivot));
            summarize({objectBefore:before, objectAfter:after});
            return pivot ? { pivotName:pivot.name, pivot:after } : deletion('structure.pivots', op.pivotName);
        }
        var structureOps = ['set_data_validation', 'remove_data_validation', 'insert_rows', 'insert_columns', 'delete_columns', 'add_sheet', 'rename_sheet',
            'delete_sheet', 'move_sheet', 'copy_sheet', 'set_sheet_properties', 'freeze_panes',
            'set_autofilter', 'remove_autofilter', 'set_filter_criteria', 'clear_filter_criteria', 'set_print_settings', 'sort_range', 'merge_cells', 'unmerge_cells',
            'add_conditional_format', 'set_conditional_format', 'delete_conditional_format', 'insert_chart', 'set_chart', 'delete_chart', 'set_cell_hyperlink'].concat(noteOps, rangeEditOps, protectionOps, drawingOps, tableOps, pivotOps);
        var chartTypes = { column: 'bar', stackedColumn: 'barStacked', percentColumn: 'barStackedPercent', bar: 'horizontalBar',
            stackedBar: 'horizontalBarStacked', line: 'lineNormal', stackedLine: 'lineStacked', pie: 'pie', doughnut: 'doughnut',
            area: 'area', stackedArea: 'areaStacked', scatter: 'scatter' };
        var chartNames = { column: '柱形图', stackedColumn: '堆积柱形图', percentColumn: '百分比堆积柱形图', bar: '条形图', stackedBar: '堆积条形图',
            line: '折线图', stackedLine: '堆积折线图', pie: '饼图', doughnut: '圆环图', area: '面积图', stackedArea: '堆积面积图', scatter: '散点图' };
        var cfOperators = ['between', 'notBetween', 'equal', 'notEqual', 'greaterThan', 'greaterThanOrEqual', 'lessThan', 'lessThanOrEqual'];
        function structureOperation(op) { return !!op && structureOps.includes(op.op); }
        function columnIndex(letters) {
            if (typeof letters !== 'string' || !/^[A-Za-z]{1,3}$/.test(letters)) fail('INVALID_COLUMN');
            var n = 0;
            letters.toUpperCase().split('').forEach(function (c) { n = n * 26 + c.charCodeAt(0) - 64; });
            if (n > 16384) fail('INVALID_COLUMN');
            return n - 1;
        }
        function columnLetters(index) { return a1(0, index).replace(/[0-9]+$/, ''); }
        function wholeSheet() { return new window.Asc.Range(0, 0, 16383, 1048575); }
        function sheetFreeze(target) {
            var pane = target.Hb.f5b().Nba;
            return pane && pane.wq ? { rows: pane.wq.xZ(), columns: pane.wq.WX() } : { rows: 0, columns: 0 };
        }
        function cfTypeName(type) {
            var names = ['aboveAverage', 'beginsWith', 'cellIs', 'colorScale', 'containsBlanks', 'containsErrors', 'containsText', 'dataBar', 'duplicateValues',
                'expression', 'iconSet', 'notContainsBlanks', 'notContainsErrors', 'notContainsText', 'timePeriod', 'top10', 'uniqueValues', 'endsWith'];
            return names.find(function (key) { return window.Asc.c_oAscCFType[key] === type; }) || 'unknown';
        }
        var conditionalOperations = ['add_conditional_format', 'set_conditional_format', 'delete_conditional_format'];
        function ruleDescriptor(rule) {
            var type = cfTypeName(rule.type), xf = rule.Hh;
            var criteria = { type:type };
            var first = rule.asc_getValue1(), second = rule.asc_getValue2();
            if (type === 'cellIs') criteria.operator = cfOperators.find(function (key) { return window.Asc.c_oAscCFOperator[key] === rule.nk; });
            if (type === 'expression' || type === 'cellIs') criteria.formula1 = first;
            if (type === 'cellIs' && second != null) criteria.formula2 = second;
            if (type === 'containsText') criteria.text = rule.text;
            if (type === 'top10') Object.assign(criteria, { rank:rule.XMa, bottom:rule.bottom, percent:rule.percent });
            if (type === 'aboveAverage') {
                Object.assign(criteria, { aboveAverage:rule.Fia, equalAverage:rule.gFb });
                if (rule.Enb != null) criteria.standardDeviations = rule.Enb;
            }
            var visual = rule.asc_getColorScaleOrDataBarOrIconSetRule(), details = {};
            if (type === 'colorScale') {
                var colors = visual.asc_getColors().map(cfRgb);
                criteria.minColor = colors[0]; criteria.maxColor = colors[colors.length - 1];
                if (colors.length === 3) criteria.midColor = colors[1];
            }
            if (type === 'dataBar') criteria.color = cfRgb(visual.asc_getColor());
            if (!['cellIs', 'expression'].includes(type) && first != null) details.formula1 = first;
            if (rule.text != null && type !== 'containsText') details.text = rule.text;
            if (type === 'timePeriod') details.timePeriod = rule.wBa;
            if (visual) details.thresholds = visual.asc_getCFVOs().map(function (item) {
                return { type:item.asc_getType(), value:item.asc_getVal(), inclusive:item.asc_getGte() };
            });
            if (type === 'iconSet') details.iconSet = visual.asc_getIconSet();
            var format = { fill:xf && xf.fill ? hex(xf.fill.L4()) : null, color:xf && xf.font ? hex(xf.font.c) : null,
                bold:xf && xf.font ? xf.font.b : null };
            Object.keys(format).forEach(function (key) { if (format[key] == null) delete format[key]; });
            return { ranges:rule.Lf.map(addressOf).sort(), priority:rule.priority, stopIfTrue:rule.ZZb,
                rule:criteria, format:Object.keys(format).length ? format : undefined, details:details };
        }
        function cfRgb(color) {
            return color ? '#' + [color.asc_getR(), color.asc_getG(), color.asc_getB()].map(function (n) {
                return ('0' + n.toString(16)).slice(-2).toUpperCase();
            }).join('') : null;
        }
        function ruleBinary(rule, canonicalFill) {
            var xf = rule.Hh, fill = xf && xf.fill, pattern = fill && fill.Uv;
            // Reading a DXF expands a solid foreground into an identical background.
            if (canonicalFill && pattern && pattern.Ey === window.Asc.c_oAscPatternType.Solid && pattern.bgColor
                    && JSON.stringify(pack(pattern.bgColor)) === JSON.stringify(pack(pattern.fgColor))) {
                var copy = Object.assign(Object.create(fill), { Uv:Object.assign(Object.create(pattern), { bgColor:null }) });
                rule = Object.assign(Object.create(rule), { Hh:Object.assign(Object.create(xf), { fill:copy }) });
            }
            var memory = new AscCommon.TM(false);
            rule.Mk(memory);
            return memory.pka();
        }
        function ruleEntry(target, rule) {
            var id = String(rule.id);
            return Object.assign({ id:id, expected:signature({ sheet:{id:'conditionalFormat'}, address:'state', content:ruleBinary(rule) })
                .replace('xlsx-v1:', 'xlsx-cf-v1:') }, ruleDescriptor(rule));
        }
        var chartLegendPositions = ['none', 'left', 'top', 'right', 'bottom'];
        var chartDashes = ['dash', 'dashDot', 'dot', 'lgDash', 'lgDashDot', 'lgDashDotDot', 'solid', 'sysDash', 'sysDashDot', 'sysDashDotDot', 'sysDot'];
        var chartOperations = ['insert_chart', 'set_chart', 'delete_chart'];
        function isChartDrawing(drawing) { return drawing.Mc && drawing.Mc.Yb && drawing.Mc.Yb() === AscDFH.Cr; }
        function chartDrawings(model) { return model.Ug.filter(isChartDrawing); }
        function chartAnchor(drawing) { return a1(drawing.from.Wb, drawing.from.kc); }
        function chartTypeName(type) {
            return Object.keys(chartTypes).find(function (key) { return AscFormat.u5g(chartTypes[key]) === type; })
                || Object.keys(window.Asc.c_oAscChartTypeSettings).find(function (key) {
                    return key.length > 3 && window.Asc.c_oAscChartTypeSettings[key] === type;
                }) || 'unknown';
        }
        function chartTitle(chart) {
            var title = chart.Ma.title;
            if (!title) return '';
            var body = title.Ab && title.Ab.Ne || title.Yc;
            return body && body.content ? body.content.aa.map(function (p) {
                return p.aa.map(function (run) { return run.tn ? run.tn(true, false, { Ze:false, cya:true }) : ''; }).join('');
            }).join(String.fromCharCode(10)) : '';
        }
        function chartColor(value) {
            var color = value && value.fill && value.fill.color && value.fill.color.color;
            if (!color || color.type !== window.Asc.c_oAscColor.COLOR_TYPE_SRGB) return null;
            return '#' + ['R', 'G', 'B'].map(function (key) { return ('0' + color.RGBA[key].toString(16)).slice(-2).toUpperCase(); }).join('');
        }
        function chartSeries(series, index) {
            function formula(source) {
                var reference = source && (source.Cj || source.Dm);
                return reference && reference.f || null;
            }
            var line = series.la && series.la.Ig, isLine = series.parent instanceof AscFormat.eXa;
            return { seriesIndex:index, name: series.Ab && (series.Ab.val || series.Ab.Dm && series.Ab.Dm.gL && series.Ab.Dm.gL.Dg[0] && series.Ab.Dm.gL.Dg[0].val) || null,
                nameFormula: formula(series.Ab), categoryFormula: formula(series.Qi), xValuesFormula: formula(series.Yv),
                valuesFormula: formula(series.val || series.ku), fill:chartColor(series.la && series.la.vb),
                lineColor:chartColor(line && line.vb), lineWidth:line && line.w != null ? line.w / 12700 : null,
                dash:line ? chartDashes[line.ZJ] || null : null,
                marker:isLine ? series.Re ? series.Re.nx !== AscFormat.G5 : !!series.parent.Re : null };
        }
        function chartAxis(axis, index) {
            return { axisIndex:index, type:axis instanceof AscFormat.r0 ? 'value' : axis instanceof AscFormat.cXa ? 'date'
                : axis instanceof AscFormat.HKb ? 'series' : 'category',
                position:({ 0:'left', 1:'right', 2:'top', 3:'bottom' })[axis.ak] || null,
                numberFormat:axis.cm && axis.cm.lj, sourceLinked:axis.cm && axis.cm.YZ,
                min:axis.ei.min, max:axis.ei.max };
        }
        function chartGeometry(drawing) {
            return { type: drawing.ea, editAs: drawing.sca, from: Object.assign({}, drawing.from), to: Object.assign({}, drawing.to),
                pos: Object.assign({}, drawing.Oa), ext: Object.assign({}, drawing.ext) };
        }
        function chartMm(value) { return Math.round(value * 1000) / 1000; }
        function chartLayout(drawing, holder) {
            var kinds = AscCommon.kQ;
            if (drawing.ea === kinds.oUa) {
                return { x:drawing.Oa.ja, y:drawing.Oa.ka, ab:drawing.ext.sp, bb:drawing.ext.tp };
            }
            var from = holder.VPa(drawing.from), to = drawing.ea === kinds.XT ? holder.VPa(drawing.to) : null;
            function mm(value) { return holder.fba(value, 0, 3); }
            return { x:mm(from.x), y:mm(from.y), ab:to ? mm(to.x - from.x) : drawing.ext.sp,
                bb:to ? mm(to.y - from.y) : drawing.ext.tp };
        }
        function chartGeometryKey(drawing) {
            var g = chartGeometry(drawing), kinds = AscCommon.kQ;
            function marker(cell) { return [cell.kc, cell.Wb, chartMm(cell.jp), chartMm(cell.Bq)]; }
            return [g.type, g.editAs == null ? g.type : g.editAs,
                g.type === kinds.oUa ? [chartMm(g.pos.ja), chartMm(g.pos.ka)] : marker(g.from),
                g.type === kinds.XT ? marker(g.to) : [chartMm(g.ext.sp), chartMm(g.ext.tp)]];
        }
        function chartNativeProperties(chart) {
            var value = chart.p4.sY;
            return { id: value.id, name: value.name, hidden: value.eA, title: value.title, description: value.Yia };
        }
        function anchoredGraphic(graphic) {
            var copy = Object.create(graphic), transform = graphic.la && graphic.la.kb;
            // The anchor stores position and dimensions. Keep rotation and other transform fields.
            if (transform) copy.la = Object.assign(Object.create(graphic.la), { kb:Object.assign(Object.create(transform), { Ok:0, Yk:0, ab:0, bb:0 }) });
            return copy;
        }
        function chartFingerprint(drawing) {
            var chart = drawing.Mc;
            var writer = new AscCommon.z7b(new AscCommon.TM(false)), sheets = [];
            // Reference caches recalculate in the editor. Keep inline (unbound) values and all formatting.
            [['r1d', 'Ws'], ['yTc', 'gL'], ['gJf', 'lua']].forEach(function (pair) {
                var write = writer[pair[0]];
                writer[pair[0]] = function (reference) {
                    if (reference.f) {
                        reference = Object.assign(Object.create(reference), { [pair[1]]: null });
                        var separator = reference.f.lastIndexOf('!'), label = reference.f.slice(0, separator);
                        if (label.startsWith("'") && label.endsWith("'")) label = label.slice(1, -1).split("''").join("'");
                        var address = reference.f.slice(separator + 1);
                        if (separator > 0 && /^[$]?[A-Z]{1,3}[$]?[1-9][0-9]*(?::[$]?[A-Z]{1,3}[$]?[1-9][0-9]*)?$/i.test(address) && Api.GetSheet(label)) {
                            // Compare sheet names separately from the chart fingerprint.
                            sheets.push(label);
                            reference.f = 'sheet!' + address;
                        }
                    }
                    return write.call(this, reference);
                };
            });
            var labels = writer.W0;
            writer.W0 = function (value) {
                var normalized = Object.assign(Object.create(value), { n4a:value.n4a === true });
                // The converter resolves label placement even for hidden labels.
                if (!['mt', 'wV', 'WG', 'VG', 'ZF', 'X3', 'n4a', 'Y3'].some(function (key) {
                    return Array.isArray(value[key]) ? value[key].length : value[key];
                })) normalized.zI = null;
                return labels.call(this, normalized);
            };
            var plot = writer.xJf;
            writer.xJf = function (area, model) {
                var normalized = area.ge.map(function (group) {
                    var defaults = group.oe;
                    if (!defaults || ['mt', 'Zm', 'J2a', 'cm', 'separator', 'X3', 'VG', 'n4a', 'Y3', 'wV', 'WG', 'ZF', 'la', 'me'].some(function (key) {
                        return Array.isArray(defaults[key]) ? defaults[key].length : defaults[key];
                    })) return group;
                    return Object.assign(Object.create(group), { oe:null });
                });
                // Source-linked axis formats are inferred from the series and omitted on export.
                var axes = area.he.map(function (axis) {
                    return axis.cm && axis.cm.YZ === true ? Object.assign(Object.create(axis), { cm:null }) : axis;
                });
                return plot.call(this, Object.assign(Object.create(area), { ge:normalized, he:axes }), model);
            };
            var line = writer.$If;
            writer.$If = function (value) {
                return line.call(this, value.smooth === false ? Object.assign(Object.create(value), { smooth:null }) : value);
            };
            var scatterSeries = writer.GJf;
            writer.GJf = function (value) {
                return scatterSeries.call(this, value.smooth === false ? Object.assign(Object.create(value), { smooth:null }) : value);
            };
            var valueAxis = writer.WJf;
            writer.WJf = function (value) {
                // Save/reopen materializes default crossing properties on scatter axes.
                if (chart.Ma.oc.ge.every(function (group) { return group instanceof AscFormat.Iqb; })) {
                    value = Object.assign(Object.create(value), { bm:value.bm === AscFormat.vH ? null : value.bm,
                        yI:value.yI === AscFormat.GF ? null : value.yI });
                }
                return valueAxis.call(this, value);
            };
            var copy = anchoredGraphic(chart);
            if (chart.bI && !chart.Ma.oc.tHa) {
                // Save drops the preset's unused data-table entry. Keep the other style and color entries.
                copy.bI = Object.assign(Object.create(chart.bI), { mjg:function () {
                    return chart.bI.mjg().filter(function (style) { return !style || style.type !== 5; });
                } });
            }
            writer.Gec(copy);
            return { content:signature({ sheet: { id:'chart', name:'chart' }, address:'chart',
                content:[chartNativeProperties(chart), chartGeometryKey(drawing), writer.memory.pka()] }), sheets:sheets };
        }
        function sameChartFingerprint(first, second) {
            return first.content === second.content && JSON.stringify(first.sheets) === JSON.stringify(second.sheets);
        }
        function chartRead(model, drawing, fingerprint) {
            var chart = drawing.Mc, legend = chart.Ma.Uf ? chart.Ma.Uf.yig() : 0;
            var data = chart.Dig(), refs = data.Zh && AscFormat.KTb(data.Zh), ref = refs && refs.length === 1 ? refs[0] : null;
            var series = chart.xB().map(chartSeries);
            if (!ref && series.length) {
                // A separate category column can make the complete binding non-rectangular.
                var values = series.flatMap(function (item) {
                    return [item.nameFormula,item.valuesFormula].filter(Boolean).flatMap(AscFormat.KTb);
                });
                if (values.length && values.every(function (value) { return value.Hb === values[0].Hb; }))
                    ref = { Hb:values[0].Hb, Gb:values.map(function (value) { return value.Gb; }).reduce(joinedBounds) };
            }
            var geometry = chartLayout(drawing, Api.zc.Qf(model.yB()).Yg);
            var id = String(chart.Ib());
            return { id:id, chartExpected:signature({ sheet: { id:'chart' }, address:'state',
                content:fingerprint || chartFingerprint(drawing) }).replace('xlsx-v1:', 'xlsx-chart-v1:'),
                chartType: chartTypeName(chart.lz()), title: chartTitle(chart), titleFormula: chart.Ma.title && chart.Ma.title.Ab && chart.Ma.title.Ab.Dm && chart.Ma.title.Ab.Dm.f || null,
                legend: chartLegendPositions[legend] || ['leftOverlay', 'rightOverlay', 'layout', 'topRight'][legend - 5] || 'unknown',
                dataRange: ref ? addressOf(ref.Gb) : null, dataSheetId: ref ? String(ref.Hb.Cd()) : null, dataSheet: ref ? ref.Hb.Si() : null,
                seriesInRows: data.Zh ? data.t8f : null, series:series, axes:chart.Ma.oc.he.map(chartAxis), anchor: chartAnchor(drawing),
                x: chartMm(geometry.x), y: chartMm(geometry.y), width: chartMm(geometry.ab), height: chartMm(geometry.bb) };
        }
        function sheetCharts(model) {
            return chartDrawings(model).map(function (drawing) { return chartRead(model, drawing); });
        }
        function validateChart(op) {
            if (op.op !== 'insert_chart' && (typeof op.chartId !== 'string' || !op.chartId)) fail('CHART_ID_REQUIRED');
            if (op.op === 'delete_chart') return;
            if (op.op === 'set_chart' && !['dataRange', 'chartType', 'title', 'legend', 'anchor', 'width', 'height', 'seriesStyles', 'axisStyles'].some(function (key) {
                return op[key] !== undefined;
            })) fail('CHART_FIELDS_REQUIRED');
            if (op.chartType !== undefined && !Object.hasOwnProperty.call(chartTypes, op.chartType)) fail('INVALID_CHART_TYPE');
            if (op.dataRange !== undefined && (typeof op.dataRange !== 'string' || !/^[A-Z]{1,3}[1-9][0-9]*:[A-Z]{1,3}[1-9][0-9]*$/.test(op.dataRange))) fail('INVALID_RANGE');
            if (op.anchor !== undefined && (typeof op.anchor !== 'string' || !/^[A-Z]{1,3}[1-9][0-9]*$/.test(op.anchor))) fail('INVALID_RANGE');
            if (op.title !== undefined && (typeof op.title !== 'string' || op.title.length > 255)) fail('INVALID_CHART_TITLE');
            if (op.legend !== undefined && !chartLegendPositions.includes(op.legend)) fail('INVALID_CHART_LEGEND');
            ['width', 'height'].forEach(function (key) {
                if (op[key] !== undefined && !(Number.isFinite(op[key]) && op[key] >= 20 && op[key] <= 500)) fail('INVALID_CHART_SIZE');
            });
            if (op.seriesInRows !== undefined && typeof op.seriesInRows !== 'boolean') fail('INVALID_CHART_SERIES');
            if (op.dataSheetId !== undefined && (typeof op.dataSheetId !== 'string' || !op.dataSheetId)) fail('SHEET_ID_REQUIRED');
            if (op.dataRange === undefined && (op.dataSheetId !== undefined || op.seriesInRows !== undefined || op.categoryRange !== undefined)) fail('CHART_DATA_RANGE_REQUIRED');
        }
        function applyChartStyles(chart, seriesStyles = [], axisStyles = []) {
            function paint(rgb) {
                var n = parseInt(rgb.slice(1), 16);
                return AscFormat.u0(n >> 16, n >> 8 & 255, n & 255);
            }
            var series = chart.xB(), axes = chart.Ma.oc.he;
            seriesStyles.forEach(function (style) {
                var slot = series[style.seriesIndex];
                if (!slot) fail('CHART_SERIES_NOT_FOUND');
                if (style.marker !== undefined && !(slot.parent instanceof AscFormat.eXa)) fail('CHART_MARKER_REQUIRES_LINE');
            });
            axisStyles.forEach(function (style) {
                var axis = axes[style.axisIndex];
                if (!axis) fail('CHART_AXIS_NOT_FOUND');
                var lower = style.min === undefined ? axis.ei.min : style.min;
                var upper = style.max === undefined ? axis.ei.max : style.max;
                if (lower != null && upper != null && lower >= upper) fail('INVALID_CHART_AXIS_BOUNDS');
                if (axis.ei.HI != null && (lower != null && lower <= 0 || upper != null && upper <= 0)) fail('INVALID_CHART_AXIS_BOUNDS');
            });
            seriesStyles.forEach(function (style) {
                var slot = series[style.seriesIndex];
                if (['fill', 'lineColor', 'lineWidth', 'dash'].some(function (key) { return style[key] !== undefined; })) {
                    var props = slot.la ? slot.la.mb() : new AscFormat.dh();
                    if (style.fill !== undefined) props.Xf(paint(style.fill));
                    if (style.lineColor !== undefined || style.lineWidth !== undefined || style.dash !== undefined) {
                        var line = props.Ig || new AscFormat.Uq();
                        if (style.lineColor !== undefined) line.vb = paint(style.lineColor);
                        if (style.lineWidth !== undefined) line.w = Math.round(style.lineWidth * 12700);
                        if (style.dash !== undefined) { line.ZJ = chartDashes.indexOf(style.dash); line.zH = null; }
                        props.Nn(line);
                    }
                    slot.ig(props);
                }
                if (style.marker !== undefined) {
                    var marker = slot.Re;
                    if (!marker) { marker = new AscFormat.q0(); slot.Ot(marker); }
                    if (!style.marker) marker.C1(AscFormat.G5);
                    else if (marker.nx == null || marker.nx === AscFormat.G5) marker.C1(AscFormat.Kcc);
                }
            });
            axisStyles.forEach(function (style) {
                var axis = axes[style.axisIndex];
                if (style.numberFormat !== undefined) {
                    var format = axis.cm;
                    // Source-linked formats synthesized on import have no history ID.
                    if (!format || !format.Ya) { format = new AscFormat.IY(); axis.OM(format); }
                    format.cK(style.numberFormat); format.Tfa(false);
                }
                if (style.min !== undefined || style.max !== undefined) {
                    if (style.min !== undefined) axis.ei.yZb(style.min);
                    if (style.max !== undefined) axis.ei.xZb(style.max);
                }
            });
        }
        function chartBinding(target, op) {
            if (op.dataRange === undefined) return null;
            var source = op.dataSheetId === undefined ? target : sheet(undefined, op.dataSheetId);
            var address = normalRange(source, op.dataRange);
            var reference = AscCommon.$R.c8a(source.GetName()) + '!' + absoluteRange(address);
            return { reference: reference, ranges: AscFormat.KTb(reference), dataRange: address, model: source.Hb };
        }
        function subsetChartSeries(chart, binding, inRows) {
            // Narrow an existing plot to full series without regenerating their
            // labels, categories, caches or individually authored formatting.
            var source = binding.ranges[0], box = source.Gb, retained = [];
            function reference(formula) {
                var refs = formula && AscFormat.KTb(formula);
                return refs && refs.length === 1 && refs[0].Hb === source.Hb ? refs[0].Gb : null;
            }
            var slots = chart.xB();
            for (var i = 0; i < slots.length; ++i) {
                var state = chartSeries(slots[i]), values = reference(state.valuesFormula), name = reference(state.nameFormula);
                if (!values || !name || !box.vr(values) || !box.vr(name)) continue;
                if (inRows ? name.za === box.za && values.za === box.za + 1 && values.Za === box.Za
                    : name.ya === box.ya && values.ya === box.ya + 1 && values.Wa === box.Wa) retained.push(slots[i]);
            }
            if (!retained.length) return null;
            var category = chartSeries(retained[0]).categoryFormula;
            var categories = reference(category), size = inRows ? box.Wa - box.ya + 1 : box.Za - box.za + 1;
            var includesCategories = categories && box.vr(categories);
            if (size !== retained.length + (includesCategories ? 1 : 0)) return null;
            return slots.filter(function (slot) { return !retained.includes(slot); });
        }
        function chartSetGeometry(drawing, view, at, op) {
            var g = chartGeometry(drawing), holder = view.Yg, layout = chartLayout(drawing, holder);
            var start = at ? { kc:at.za, Wb:at.ya, jp:0, Bq:0 } : g.from;
            var point = g.type === AscCommon.kQ.oUa && !at
                ? { x:holder.fba(layout.x, 3, 0), y:holder.fba(layout.y, 3, 0) } : holder.VPa(start);
            var w = op.width === undefined ? layout.ab : op.width, h = op.height === undefined ? layout.bb : op.height;
            if (!(w > 0 && h > 0)) fail('INVALID_CHART_SIZE');
            var end = view.foa(point.x + holder.fba(w, 3, 0), point.y + holder.fba(h, 3, 0), false, false);
            drawing.Mc.fBa(start.kc, start.jp, start.Wb, start.Bq, end.kc, holder.fba(end.jp, 0, 3), end.Wb,
                holder.fba(end.Bq, 0, 3), holder.fba(point.x, 0, 3), holder.fba(point.y, 0, 3), w, h);
        }
        function chartRefresh(chart, view) {
            chart.qZc(); chart.Tfb(); chart.ty(); chart.Lfa(); chart.qh();
            view.Yg.hN();
        }
        function chartRestore(target, drawing, state) {
            var view = Api.zc.Qf(target.GetIndex());
            var encoded = new window.Asc.asc_CChartBinary();
            encoded.asc_setBinary(state.binary);
            var decoded = encoded.Zx(target.Hb), chart = drawing && drawing.Mc;
            chart.MR(decoded.Ma);
            var g = state.geometry;
            chart.ynb(g.type); if (g.editAs != null) chart.nAc(g.editAs);
            chart.fBa(g.from.kc, g.from.jp, g.from.Wb, g.from.Bq, g.to.kc, g.to.jp, g.to.Wb, g.to.Bq, g.pos.ja, g.pos.ka, g.ext.sp, g.ext.tp);
            chartRefresh(chart, view);
        }
        function chartApply(op, target, summarize) {
            var model = target.Hb;
            var drawing = op.op === 'insert_chart' ? null : chartDrawings(model).find(function (item) { return String(item.Mc.Ib()) === op.chartId; });
            if (op.op !== 'insert_chart' && !drawing) fail('CHART_NOT_FOUND');
            var chart = drawing && drawing.Mc, prior = drawing && chartRead(model, drawing);
            var binding = chartBinding(target, op), at = op.anchor === undefined ? null : range(target, op.anchor, true).Zh.Gb;
            var type = op.chartType === undefined ? chart.lz() : AscFormat.u5g(chartTypes[op.chartType]);
            var seriesInRows = op.seriesInRows === undefined ? !!(prior && prior.seriesInRows) : op.seriesInRows;
            var removedSeries = binding && chart && chart.lz() === type && !AscFormat.PAb(type)
                && seriesInRows === !!prior.seriesInRows && subsetChartSeries(chart, binding, seriesInRows);
            var series = binding && !removedSeries && new AscFormat.OGc(null).wyb(binding.ranges, seriesInRows, AscFormat.PAb(type));
            if (binding && !removedSeries && (!series || !series.length || series.length > 255)) fail('INVALID_CHART_DATA');
            var view = Api.zc.Qf(target.GetIndex());
            if (op.op === 'delete_chart') {
                chart.q_(); view.Yg.hN();
                summarize({ chartBefore:prior, chart:null });
                return deletion('structure.charts', prior.id);
            }
            // Only failed in-place edits need a chart rollback, not successful edits or deletion.
            var before = drawing && { fingerprint:chartFingerprint(drawing),
                binary:new window.Asc.asc_CChartBinary(chart).asc_getBinary(), geometry:chartGeometry(drawing) };
            if (op.op === 'insert_chart') {
                target.AddChart(binding.reference, seriesInRows, chartTypes[op.chartType], 2,
                    (op.width || 160) * 36000, (op.height || 90) * 36000, at.za, 0, at.ya, 0);
                drawing = model.Ug[model.Ug.length - 1]; chart = drawing.Mc;
            }
            try {
                if (chart.lz() !== type) {
                    chart.aeb(type);
                    if (chart.lz() !== type) fail('UNSUPPORTED_CHART_TYPE_CHANGE');
                }
                if (removedSeries) removedSeries.forEach(function (slot) { slot.remove(); });
                else if (series && before) chart.shc(series);
                if (op.categoryRange) {
                    var categories = AscCommon.$R.c8a(binding.model.Si()) + '!' + absoluteRange(normalRange(Api.GetSheet(binding.model.Si()),op.categoryRange));
                    chart.xB().forEach(function (slot) { if (AscFormat.PAb(type)) slot.ghd(categories); else slot.mte(categories); });
                }
                if (op.title !== undefined && (!prior || prior.title !== op.title)) AscFormat.g9d(chart, op.title, 14);
                if (op.legend !== undefined && (!prior || prior.legend !== op.legend)) AscFormat.xRe(chart, op.legend);
                applyChartStyles(chart, op.seriesStyles, op.axisStyles);
                var move = at && (at.za !== drawing.from.kc || at.ya !== drawing.from.Wb);
                if (prior) {
                    var width = op.width === prior.width ? undefined : op.width, height = op.height === prior.height ? undefined : op.height;
                    if (move || width !== undefined || height !== undefined) chartSetGeometry(drawing, view, move ? at : null, { width:width, height:height });
                }
                chartRefresh(chart, view);
                // Refresh can replace the anchor wrapper when creating the target
                // sheet's drawing view. The chart object itself is preserved.
                var index = model.Ug.findIndex(function (item) { return item.Mc === chart; });
                if (index < 0) fail('CHART_NOT_APPLIED');
                drawing = model.Ug[index];
                var fingerprint = chartFingerprint(drawing);
                var descriptor = chartRead(model, drawing, fingerprint);
                if (op.categoryRange && descriptor.series.some(function (item) { return (AscFormat.PAb(type) ? item.xValuesFormula : item.categoryFormula) !== categories; })) fail('CHART_DATA_NOT_APPLIED');
                if (binding && (!descriptor.series.length || descriptor.series.some(function (item) {
                    var refs = item.valuesFormula && AscFormat.KTb(item.valuesFormula);
                    return !refs || !refs.length || refs.some(function (ref) {
                        var box = binding.ranges[0].Gb, b = ref.Gb;
                        return ref.Hb !== binding.model || b.za < box.za || b.ya < box.ya || b.Za > box.Za || b.Wa > box.Wa;
                    });
                }))) fail('CHART_DATA_NOT_APPLIED');
                if (before && sameChartFingerprint(fingerprint, before.fingerprint))
                    return { chartId:descriptor.id, anchor:descriptor.anchor, dataRange:descriptor.dataRange, chart:descriptor };
            } catch (error) {
                if (!before) chart.q_();
                else chartRestore(target, model.Ug.find(function (item) { return item.Mc === chart; }), before);
                throw error;
            }
            summarize({ chartBefore:prior, chart:descriptor, seriesStyles:op.seriesStyles, axisStyles:op.axisStyles });
            return { chartId:descriptor.id, anchor:descriptor.anchor, dataRange:descriptor.dataRange, chart:descriptor };
        }
        function describeChart(patch) {
            var before = patch.chartBefore, after = patch.chart, instance = after || before;
            var { seriesStyles = [], axisStyles = [] } = patch;
            function describe(value) {
                if (!value) return '（无此图表）';
                return [value.title ? '「' + value.title + '」' : '无标题', chartNames[value.chartType] || '图表',
                    value.dataRange ? '数据 ' + value.dataSheet + '!' + value.dataRange : value.series.length + ' 个系列',
                    '左上角 ' + value.anchor, value.width + ' × ' + value.height + ' 毫米',
                    '图例 ' + ({ none:'无', left:'左', right:'右', top:'上', bottom:'下' }[value.legend] || value.legend)]
                    .concat(seriesStyles.map(function (style) {
                        var item = value.series[style.seriesIndex];
                        if (!item) return '（无此系列）';
                        return (item.name || '系列 ' + (item.seriesIndex + 1)) + ' ' + [
                            style.fill !== undefined ? '填充 ' + (item.fill || '默认') : null,
                            style.lineColor !== undefined ? '线条 ' + (item.lineColor || '默认') : null,
                            style.lineWidth !== undefined ? '线宽 ' + (item.lineWidth == null ? '默认' : item.lineWidth + ' 磅') : null,
                            style.dash !== undefined ? '线型 ' + (item.dash || '默认') : null,
                            style.marker !== undefined ? (item.marker ? '显示标记' : '隐藏标记') : null
                        ].filter(Boolean).join(' / ');
                    }), axisStyles.map(function (style) {
                        var axis = value.axes[style.axisIndex];
                        if (!axis) return '（无此坐标轴）';
                        return (axis.type === 'value' ? '数值轴' : '坐标轴') + ' ' + [
                            style.numberFormat !== undefined ? '数字格式 ' + (axis.numberFormat || '默认') : null,
                            style.min !== undefined ? '最小值 ' + (axis.min == null ? '自动' : axis.min) : null,
                            style.max !== undefined ? '最大值 ' + (axis.max == null ? '自动' : axis.max) : null
                        ].filter(Boolean).join(' / ');
                    })).join('，');
            }
            return { sheet:patch.sheet, address:instance.anchor,
                label:({ insert_chart:'插入', set_chart:'修改', delete_chart:'删除' }[patch.action]) + (chartNames[instance.chartType] || '图表'),
                before:describe(before), after:describe(after) };
        }
        var filterOperators = { equal:'equals', notEqual:'doesNotEqual', greaterThan:'isGreaterThan',
            greaterThanOrEqual:'isGreaterThanOrEqualTo', lessThan:'isLessThan', lessThanOrEqual:'isLessThanOrEqualTo' };
        function filterState(target, table) {
            var model = target.Hb, filter = table ? table.Wi : model.Wi, criteria = {}, filteredRows = [];
            if (!filter) return { range:null, criteria:criteria, filteredRows:filteredRows };
            var bounds = filter.ac, ops = window.Asc.c_oAscCustomAutoFilter;
            (filter.Wn || []).filter(function (item) { return item.bda(); }).forEach(function (item) {
                var rule;
                if (item.aJ && !item.aJ.BU.length) {
                    var values = Object.keys(item.aJ.Naa).sort();
                    if (item.aJ.OL) values.unshift('');
                    rule = { values:values };
                } else if (item.CO && item.CO.asc_getCustomFilters().length === 1) {
                    var custom = item.CO.asc_getCustomFilters()[0], operator = custom.asc_getOperator(), value = custom.asc_getVal();
                    var key = Object.keys(filterOperators).find(function (key) { return ops[filterOperators[key]] === operator; });
                    if (operator === ops.contains) rule = { contains:value };
                    else if (operator === ops.equals && value.length > 2 && value.startsWith('*') && value.endsWith('*'))
                        rule = { contains:value.slice(1, -1) };
                    else if (key && value.trim() && Number.isFinite(Number(value))) rule = { comparison:key, number:Number(value) };
                } else if (item.$C && item.$C.asc_getTop() && !item.$C.asc_getPercent()) rule = { topN:item.$C.asc_getVal() };
                if (!rule) {
                    var binary = new AscCommon.TM(false);
                    item.Mk(binary);
                    rule = { native:binary.$Gb(0, binary.ua) };
                }
                criteria[columnLetters(bounds.za + item.BO)] = rule;
            });
            if (filter.bda()) for (var row = bounds.ya + 1; row <= bounds.Wa; row++) {
                if (model.fV(row) && filter.wfe(model, null, row, bounds.za)) filteredRows.push(row + 1);
            }
            return { range:addressOf(bounds), criteria:criteria, filteredRows:filteredRows };
        }
        function sheetStateExpected(target, address, state) {
            return signature({ sheet:{id:'object'}, address:'state', content:state });
        }
        function filterExpected(target, table, state) {
            return sheetStateExpected(target, table ? table.gv : 'filter', [state.range, state.criteria]);
        }
        function filterButton(model, bounds, column) {
            return model.Al.RQg(new window.Asc.Range(column, bounds.ya, column, bounds.ya));
        }
        function filterOptions(model, table, column, rule) {
            var A = window.Asc, options = new A.AutoFiltersOptions(), kind = new A.AutoFilterObj();
            var types = A.c_oAscAutoFilterTypes, bounds = (table ? table.Wi : model.Wi).ac;
            options.URg(filterButton(model, bounds, column));
            if (table) options.displayName = table.gv;
            options.ini(bounds.Wa); // Keep the explicitly selected filter range.
            options.asc_setFilterObj(kind);
            if (rule.values) {
                // Include choices hidden by other columns, as in the native filter dialog.
                var items = model.Al.ROh(table || model.Wi, column - bounds.za, false, { $yi:true }).values;
                var wanted = new Set(rule.values.map(function (value) { return value.toLowerCase(); }));
                items.forEach(function (item) { item.asc_setVisible(wanted.has(item.asc_getText().toLowerCase())); });
                if (items.some(function (item) { return item.asc_getIsDateFormat() && item.asc_getVisible(); })) fail('UNSUPPORTED_FILTER_CRITERIA');
                if (new Set(items.filter(function (item) { return item.asc_getVisible(); }).map(function (item) {
                    return item.asc_getText().toLowerCase(); })).size !== wanted.size) fail('FILTER_VALUE_NOT_FOUND');
                options.nmd(items);
                kind.asc_setType(types.Filters);
            } else if (rule.topN !== undefined) {
                var top = new A.Top10();
                top.asc_setTop(true); top.asc_setPercent(false); top.asc_setVal(rule.topN);
                kind.asc_setType(types.Top10); kind.asc_setFilter(top);
            } else {
                var condition = new A.CustomFilter(), custom = new A.CustomFilters();
                condition.asc_setOperator(A.c_oAscCustomAutoFilter[rule.contains === undefined ? filterOperators[rule.comparison] : 'contains']);
                condition.asc_setVal(rule.contains === undefined ? String(rule.number) : rule.contains.replace(/[~*?]/g, '~$&'));
                custom.asc_setCustomFilters([condition]); custom.asc_setAnd(true);
                kind.asc_setType(types.CustomFilters); kind.asc_setFilter(custom);
            }
            return options;
        }
        function applyFilter(target, op, table, prior) {
            var model = target.Hb, native = model.Al, create = !table && !model.Wi;
            if (table && !table.Wi) fail('TABLE_FILTER_UNSUPPORTED');
            if (model.E8 !== null) fail('UNSUPPORTED_FILTER_CONTEXT');
            if (create && !op.range) fail('NO_AUTOFILTER');
            if (!create && op.range && normalRange(target, op.range) !== prior.range) fail('AUTOFILTER_EXISTS');
            var bounds = create ? range(target, op.range, false).Zh.Gb : (table ? table.Wi : model.Wi).ac;
            if (bounds.ya === bounds.Wa || model.Fh.some(function (other) {
                return other !== table && other.ac.ya <= bounds.Wa && bounds.ya <= other.ac.Wa && (other.bda() || other.ac.Lt(bounds));
            }) || table && model.Wi && model.Wi.bda() && model.Wi.ac.ya <= bounds.Wa && bounds.ya <= model.Wi.ac.Wa
                    || model.vC.get(new window.Asc.Range(bounds.za, bounds.ya, bounds.Za, bounds.ya)).all.length)
                fail('UNSUPPORTED_FILTER_RANGE');
            var columns = op.filterColumn ? [op.filterColumn] : Object.keys(prior.criteria);
            var indices = columns.map(columnIndex);
            if (indices.some(function (column) { return column < bounds.za || column > bounds.Za; })) fail('FILTER_COLUMN_OUTSIDE_RANGE');
            if (columns.some(function (column) { return prior.criteria[column] && prior.criteria[column].native; })) fail('UNSUPPORTED_FILTER_CRITERIA');
            var visible = [], filtered = new Set(prior.filteredRows);
            for (var row = bounds.ya; row <= bounds.Wa; row++)
                if (model.fV(row) && !filtered.has(row + 1)) visible.push(row + 1);
            if (visible.length) fail('FILTER_MANUAL_HIDDEN_ROWS');
            var view = Api.zc.Qf(target.GetIndex());
            if (create) {
                native.PHb(null, bounds.clone(), null);
                if (!model.Wi || addressOf(model.Wi.ac) !== addressOf(bounds)) fail('STRUCTURE_NOT_APPLIED');
            }
            if (op.op === 'set_filter_criteria') {
                var options;
                try { options = filterOptions(model, table, indices[0], op.criteria); }
                catch (error) { if (create) native.JTg(model.Wi.ac.clone()); throw error; }
                native.mQe(options, bounds.clone());
            } else indices.forEach(function (column, index) {
                if (prior.criteria[columns[index]]) native.iTg(filterButton(model, bounds, column), table ? table.gv : null);
            });
            view.c4b(bounds, target.GetIndex() !== Api.asc_getActiveWorksheetIndex());
            return columns;
        }
        var paperSizes = { Letter:[215.9, 279.4], Legal:[215.9, 355.6], A3:[297, 420], A4:[210, 297], A5:[148, 210] };
        var marginFields = { left:'left', right:'right', top:'top', bottom:'bottom', header:'header', footer:'Wea' };
        var printFields = ['orientation', 'paperSize', 'margins', 'scalePercent', 'fit', 'printArea', 'repeatRows', 'repeatColumns', 'header', 'footer'];
        function printName(model, name) {
            var item = model.Qb.L5a(name, model.Cd());
            return item && item.gH === model.Cd() ? item : null;
        }
        function printSettings(target) {
            var model = target.Hb, settings = Api.asc_getPageOptions(target.GetIndex(), true), page = settings.asc_getPageSetup();
            var area = printName(model, 'Print_Area'), margins = {}, native = settings.asc_getPageMargins();
            Object.keys(marginFields).forEach(function (key) {
                var mm = native[marginFields[key]];
                margins[key] = mm == null ? null : Math.round(mm / 25.4 * 1e8) / 1e8;
            });
            var specified = page.docsysPaperSizeMissing !== true, fit = !!(model.kv && model.kv.V9);
            var size = Object.keys(paperSizes).find(function (key) {
                return paperSizes[key][0] === page.width && paperSizes[key][1] === page.height;
            });
            return { paperSizeSpecified:specified, paperWidthMm:page.width, paperHeightMm:page.height,
                orientation:page.orientation === window.Asc.dCa.Ulb ? 'landscape' : 'portrait',
                paperSize:specified ? size || 'other' : '', scale:page.scale, scalePercent:fit ? null : page.scale,
                fit:fit ? { wide:page.Bwa, tall:page.Awa } : null, nativeFit:{ wide:page.Bwa, tall:page.Awa }, margins:margins,
                printArea:area ? area.Oh.split(',').map(function (part) { return part.slice(part.lastIndexOf('!') + 1).replaceAll('$', ''); }).join(',') : '',
                repeatRows:(settings.asc_getPrintTitlesHeight() || '').replaceAll('$', ''),
                repeatColumns:(settings.asc_getPrintTitlesWidth() || '').replaceAll('$', ''),
                header:model.eN.XQ ? model.eN.XQ.tx : '', footer:model.eN.WQ ? model.eN.WQ.tx : '' };
        }
        function updatePrintName(target, key, reference) {
            var model = target.Hb, current = printName(model, key);
            if (reference) model.Qb.W7a(current && current.eyb(), new window.Asc.asc_CDefName(key, reference, target.GetIndex(), null, null, null, true));
            else if (current) model.Qb.WDe(current.eyb());
        }
        function updatePrintSettings(target, op) {
            var model = target.Hb, page = model.XM.S3, margins = model.XM.CT, view = Api.zc.Qf(target.GetIndex());
            var area = op.printArea;
            if (area) area = area.split(',').map(function (part) { return absoluteRange(normalRange(target, part)); }).join(',');
            if (op.repeatRows && op.repeatRows.split(':').some(function (row) { return Number(row) > 1048576; })) fail('INVALID_PRINT_TITLES');
            if (op.repeatColumns) op.repeatColumns.split(':').forEach(columnIndex);
            var history = window.AscCommon.History;
            history.kg(); history.Qp();
            try {
                if (op.orientation !== undefined) page.asc_setOrientation(op.orientation === 'landscape' ? window.Asc.dCa.Ulb : window.Asc.dCa.QFa);
                if (op.paperSize !== undefined) {
                    var size = paperSizes[op.paperSize] || [op.paperWidthMm, op.paperHeightMm];
                    page.asc_setWidth(size[0]); page.asc_setHeight(size[1]);
                    if (op.paperSize === '') page.docsysSetPaperSizeMissing(true);
                }
                if (op.fit || op.scalePercent != null) {
                    model.p1g(!!op.fit);
                    var dimensions = op.fit || op.nativeFit;
                    if (dimensions) { page.asc_setFitToWidth(dimensions.wide); page.asc_setFitToHeight(dimensions.tall); }
                    page.asc_setScale(op.fit ? op.scale || 100 : op.scalePercent);
                }
                if (op.margins) Object.keys(op.margins).forEach(function (key) {
                    margins['asc_set' + key[0].toUpperCase() + key.slice(1)](op.margins[key] == null ? null : op.margins[key] * 25.4);
                });
                var prefix = "'" + target.GetName().replaceAll("'", "''") + "'!";
                if (area !== undefined) updatePrintName(target, 'Print_Area', area && area.split(',').map(function (part) { return prefix + part; }).join(','));
                if (op.repeatRows !== undefined || op.repeatColumns !== undefined) {
                    var current = Api.asc_getPageOptions(target.GetIndex(), true);
                    var titles = [op.repeatColumns === undefined ? current.asc_getPrintTitlesWidth() : op.repeatColumns,
                        op.repeatRows === undefined ? current.asc_getPrintTitlesHeight() : op.repeatRows];
                    updatePrintName(target, 'Print_Titles', titles.filter(Boolean).map(function (part) {
                        return prefix + part.replaceAll('$', '').split(':').map(function (point) { return '$' + point; }).join(':');
                    }).join(','));
                }
                if (op.header !== undefined) model.eN.KJb(op.header ? (/^&[LCR]/.test(op.header) ? '' : '&C') + op.header : null);
                if (op.footer !== undefined) model.eN.JJb(op.footer ? (/^&[LCR]/.test(op.footer) ? '' : '&C') + op.footer : null);
                model.eN.pe(); view.Cmd(); Api.YPe(model.Ya);
            } finally { history.Eo(); }
        }
        function sheetStructure(target) {
            var model = target.Hb;
            var charts = sheetCharts(model), filter = filterState(target);
            filter.expected = filterExpected(target, null, filter);
            return { autoFilter:filter.range, autoFilterActive:Object.keys(filter.criteria).length > 0, filter:filter,
                tables: model.Fh.map(function (table) {
                    var entry = objectEntry(target,tableFacts(table));
                    entry.filter = filterState(target,table);
                    entry.filter.expected = filterExpected(target, table, entry.filter);
                    return entry;
                }),
                pivots: model.Xo.map(function (pivot) { return objectEntry(target,pivotFacts(pivot)); }),
                freeze: sheetFreeze(target),
                merges: model.vC.get(wholeSheet()).all.map(function (item) { return addressOf(item.Gb); }).sort(),
                conditionalFormats: model.TF.map(function (rule) { return ruleEntry(target, rule); })
                    .sort(function (a, b) { return a.priority - b.priority || a.id.localeCompare(b.id); }),
                charts: charts,
                otherObjects: model.Ug.length - charts.length };
        }
        // Content-based print of every sheet's structural state (no runtime object IDs).
        function structureExpected(target) {
            var s = sheetStructure(target);
            return signature({ sheet: { id:'structure' }, address: 'state', content: [s.autoFilter, s.filter.criteria,
                s.tables.map(function (t) { return t.expected; }), s.pivots.map(function (p) { return p.expected; }), s.freeze,
                s.merges, s.conditionalFormats.map(function (r) { return r.expected; }).sort(),
                s.charts.map(function (c) { return c.chartExpected; }).sort(), s.otherObjects] }).replace('xlsx-v1:', 'xlsx-structure-v1:');
        }
        function workbookExpected() {
            return signature({ sheet: { id: 'workbook' }, address: 'state', content: Api.GetSheets().map(function (target) { return target.GetName(); }) }).replace('xlsx-v1:', 'xlsx-workbook-v1:');
        }
        function guardSheetCopy(target) {
            var model = target.Hb;
            if (model.Xo.length || model.NV.length || model.KE.length || model.Ct.length || model.rq.length
                    || model.Ug.some(function (drawing) {
                        return !isChartDrawing(drawing) && !isImageDrawing(drawing) && !isPlainShape(drawing);
                    })) fail('UNSUPPORTED_SHEET_CONTENT');
        }
        function copiedSheetPrint(target, visit, dimension) {
            var cells = {}, rows = {}, columns = {}, model = target.Hb;
            function remember(state) { if (state.content || state.style) cells[state.address] = copyCellPrint(state); return false; }
            if (visit) visit(remember);
            else model.Jld(function (raw) { remember(snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd))); });
            var indices = dimension ? dimension.indices : { row: [], column: [] };
            function add(axis, index, style) {
                var state = dimension ? dimension.read(axis, index) : dimensionSnapshot(target, axis, index);
                var key = copyDimensionPrint(state, style), empty = copyDimensionPrint({ sheet: state.sheet, axis: axis, index: index,
                    props: axis === 'row' ? new sdk.rPe() : new sdk.qPe(), autoHeight: false }, null);
                if (key !== empty) (axis === 'row' ? rows : columns)[index] = key;
            }
            model.EUc(function (raw) { add('row', raw.index, pack(raw.Rd)); });
            model.JG.forEach(function (raw, index) { if (raw) add('column', index, pack(raw.Rd)); });
            indices.row.forEach(function (index) { if (!rows[index]) add('row', +index, null); });
            indices.column.forEach(function (index) { if (!columns[index]) add('column', +index, null); });
            return signature({ sheet: { id: 'copy', name: 'copy' }, address: 'sheet-content', content: [cells, rows, columns] });
        }
        function copiedSheetObjects(target, view, readCell) {
            var model = target.Hb, notes = {}, links = {};
            model.NQ.forEach(function (note) {
                if (!note.asc_getDocumentFlag()) notes[a1(note.asc_getRow(), note.asc_getCol())] = noteProof(noteState(note));
            });
            Object.keys(view && view.notes || {}).forEach(function (address) {
                var note = view.notes[address];
                if (note) notes[address] = noteProof(note); else delete notes[address];
            });
            model.FI.get(wholeSheet()).all.forEach(function (item) {
                var address = addressOf(item.Gb);
                links[address] = hyperlinkFields(item.data);
            });
            if (view) Object.keys(view.cells).forEach(function (address) {
                var link = readCell(target, address).hyperlink;
                if (link) links[address] = link; else delete links[address];
            });
            var charts = view && view.chartSlots
                ? view.chartSlots.filter(Boolean).map(function (item) { return item.fingerprint; })
                : chartDrawings(model).map(chartFingerprint);
            var images = model.Ug.filter(isImageDrawing).map(function (drawing) {
                var sources = [];
                drawing.Mc.kJ(sources);
                return [chartGeometryKey(drawing), sources.map(function (url) {
                    var marker = url.lastIndexOf('/media/');
                    return marker < 0 ? url : url.slice(marker + 1);
                })];
            });
            var shapes = model.Ug.filter(isPlainShape).map(function (drawing) {
                var memory = new AscCommon.TM(false);
                AscCommon.Qba.cUc();
                AscCommon.Qba.p_a(memory, anchoredGraphic(drawing.Mc), null, null, null);
                return [chartGeometryKey(drawing), memory.pka()];
            });
            var rules = (view && view.conditionalFormats || model.TF.map(conditionalState))
                .map(function (rule) { return rule.proof; }).sort();
            var validations = view && view.dataValidations || validationRules(target).map(validationDescribe);
            // Native protection also carries its owning sheet and temporary verification state.
            var protection = model.UG && Object.assign({}, model.UG, { sKa:undefined, wGb:undefined });
            return [notes, links, charts, images, shapes, rules, validationKeys(validations), protection,
                model.Fh.map(function (table) { return [table.gv, addressOf(table.ac), table.TableStyleInfo && table.TableStyleInfo.Name]; })];
        }
        function copyCellPrint(state) {
            return [state.address, state.content && [state.content.formula, state.content.formula ? null : unpack(state.content.value), state.content.array], canonicalStyle(state.style)];
        }
        function copyDimensionPrint(state, style) {
            return structuralRowSignature(Object.assign({}, state, { sheet: { name: 'copy' }, style: style }));
        }
        function refreshSheetOrder() {
            Api.zc.eKe(); Api.zc.C6b(); Api.lzd();
        }
        function moveSheet(target, index) {
            Api.fk.p0e(target.GetIndex(), index);
            refreshSheetOrder();
        }
        function deleteSheet(target) {
            Api.fk.UFg(target.GetIndex());
            refreshSheetOrder();
        }
        function visibleAfterRemoving(target) {
            return Api.GetSheets().some(function (item) { return item.Hb !== target.Hb && !item.Hb.FD(); });
        }
        function sheetView(target) { return { target: target, selected: target.GetRangeByNumber(0, 0) }; }
        function setSheetProperties(target, hidden, tab) {
            if (hidden !== undefined && hidden !== sheetProperties(target).hidden) target.Hb.SZ(hidden === 'veryHidden' ? 2 : hidden);
            if (tab !== undefined) target.Hb.D1g(unpack(tab));
        }
        function changedFormulas(before) {
            return before.flatMap(function (state) {
                var current = range(Api.GetSheet(state.sheet.name), state.address, true).Zh.Ps();
                return current === state.formula ? [] : [{ sheet:state.sheet, address:state.address, before:state.formula, after:current }];
            });
        }
        function chartSourcesIntersect(model, area, excluded) {
            var bounds = new sdk.Range(model, area.ya, area.za, area.Wa, area.Za);
            return Api.GetSheets().some(function (owner) {
                return owner.Hb !== excluded && chartDrawings(owner.Hb).some(function (drawing) {
                    var references = [];
                    drawing.Mc.Cqa([bounds], references);
                    return references.length;
                });
            });
        }
        function isImageDrawing(drawing) {
            return drawing.Mc && [AscDFH.uT, AscDFH.Kz].includes(drawing.Mc.Yb());
        }
        function isPlainShape(drawing) {
            return drawing.Mc && drawing.Mc.Yb() === AscDFH.Tp && !drawing.Mc.So;
        }
        function validSheetName(name) {
            var forbidden = ['[', ']', ':', '*', '?', '/', String.fromCharCode(92)];
            if (typeof name !== 'string' || !name.trim() || name.length > 31 || name !== name.trim()
                    || forbidden.some(function (c) { return name.indexOf(c) >= 0; }) || name.charAt(0) === "'" || name.charAt(name.length - 1) === "'") fail('INVALID_SHEET_NAME');
            if (Api.GetSheets().some(function (item) { return item.GetName().toLowerCase() === name.toLowerCase(); })) fail('SHEET_NAME_EXISTS');
        }
        function absoluteRange(address) {
            return address.split(':').map(function (part) { return part.replace(/^([A-Z]+)([0-9]+)$/, '$$$1$$$2'); }).join(':');
        }
        function normalRange(target, address) { return addressOf(range(target, address, false).Zh.Gb); }
        function validateStructure(op) {
            if (protectionOps.includes(op.op) || drawingOps.includes(op.op) || nativeObjectOp(op.op)) return;
            var keys = { add_cell_note:['sheetId', 'cell', 'text', 'expected'], edit_cell_note:['sheetId', 'cell', 'text', 'expected'],
                insert_cells:['sheetId', 'range', 'shift', 'expected'], delete_cells:['sheetId', 'range', 'shift', 'expected'],
                copy_range:['sheetId', 'range', 'destinationSheetId', 'destination', 'pasteMode', 'expected'],
                cut_range:['sheetId', 'range', 'destinationSheetId', 'destination', 'expected'],
                fill_series:['sheetId', 'range', 'seedRange', 'fillMode', 'expected'],
                delete_cell_note:['sheetId', 'cell', 'expected'], set_cell_hyperlink: ['sheetId', 'cell', 'expected'],
                set_data_validation:['sheetId', 'range', 'rule', 'expected'], remove_data_validation:['sheetId', 'range', 'expected'], insert_rows: ['sheetId', 'row', 'count', 'expected'], insert_columns: ['sheetId', 'column', 'count', 'expected'],
                delete_columns: ['sheetId', 'column', 'count', 'expected'], add_sheet: ['name', 'expected'], rename_sheet: ['sheetId', 'name', 'expected'],
                delete_sheet: ['sheetId', 'expected'], move_sheet: ['sheetId', 'toIndex', 'expected'], copy_sheet: ['sheetId', 'name', 'toIndex', 'expected'],
                set_sheet_properties: ['sheetId', 'expected'],
                freeze_panes: ['sheetId', 'rows', 'columns', 'expected'], set_autofilter: ['sheetId', 'range', 'expected'],
                remove_autofilter: ['sheetId', 'expected'], set_filter_criteria: ['sheetId', 'filterColumn', 'criteria', 'expected'],
                clear_filter_criteria: ['sheetId', 'expected'], set_print_settings: ['sheetId', 'expected'], sort_range: ['sheetId', 'range', 'keys', 'hasHeader', 'expected'],
                merge_cells: ['sheetId', 'range', 'expected'], unmerge_cells: ['sheetId', 'range', 'expected'],
                add_conditional_format: ['sheetId', 'range', 'rule', 'expected'],
                set_conditional_format: ['sheetId', 'ruleId', 'expected'], delete_conditional_format: ['sheetId', 'ruleId', 'expected'],
                insert_chart: ['sheetId', 'dataRange', 'chartType', 'anchor', 'expected'],
                set_chart: ['sheetId', 'chartId', 'chartExpected'], delete_chart: ['sheetId', 'chartId', 'chartExpected'] }[op.op];
            var optional = { set_cell_hyperlink: ['url', 'location', 'displayText', 'tooltip', 'remove'], add_conditional_format: ['format'],
                set_conditional_format: ['range', 'rule', 'format'], insert_chart: ['title', 'width', 'height', 'seriesInRows', 'dataSheetId', 'categoryRange'],
                set_chart: ['dataRange', 'categoryRange', 'dataSheetId', 'seriesInRows', 'chartType', 'title', 'legend', 'anchor', 'width', 'height', 'seriesStyles', 'axisStyles'],
                set_filter_criteria: ['range', 'tableName'], clear_filter_criteria: ['filterColumn', 'tableName'], set_print_settings: printFields,
                set_sheet_properties: ['hidden', 'tabColor'], copy_range:['transpose'] }[op.op] || [];
            Object.keys(op).forEach(function (key) { if (key !== 'op' && key !== 'sheet' && !keys.includes(key) && !optional.includes(key)) fail('INVALID_STRUCTURE_FIELD'); });
            keys.forEach(function (key) { if (op[key] === undefined || op[key] === null) fail('STRUCTURE_FIELD_REQUIRED'); });
            if (['add_cell_note', 'edit_cell_note'].includes(op.op) && (typeof op.text !== 'string' || !op.text.trim() || op.text.length > 2000)) fail('INVALID_NOTE_TEXT');
            if (keys.includes('expected') && (typeof op.expected !== 'string' || !op.expected)) fail('EXPECTED_REQUIRED');
            if (op.sheetId !== undefined && (typeof op.sheetId !== 'string' || !op.sheetId)) fail('SHEET_ID_REQUIRED');
            if (op.op === 'set_cell_hyperlink') { validateCellHyperlink(op); return; }
            function integer(value, low, high, code) { if (!Number.isInteger(value) || value < low || value > high) fail(code); }
            if (op.op === 'insert_rows') { integer(op.row, 1, 1048576, 'INVALID_ROWS'); integer(op.count, 1, 1000, 'INVALID_ROWS'); if (op.row + op.count - 1 > 1048576) fail('INVALID_ROWS'); }
            if (op.op === 'insert_columns' || op.op === 'delete_columns') { integer(op.column, 1, 16384, 'INVALID_COLUMNS'); integer(op.count, 1, 100, 'INVALID_COLUMNS'); if (op.column + op.count - 1 > 16384) fail('INVALID_COLUMNS'); }
            if (op.op === 'freeze_panes') { integer(op.rows, 0, 1000, 'INVALID_FREEZE'); integer(op.columns, 0, 100, 'INVALID_FREEZE'); }
            if (['add_sheet', 'rename_sheet', 'copy_sheet'].includes(op.op)) validSheetName(op.name);
            if (op.op === 'set_sheet_properties') {
                if (op.hidden === undefined && op.tabColor === undefined || op.hidden !== undefined && ![true, false, 'veryHidden'].includes(op.hidden)) fail('INVALID_SHEET_PROPERTIES');
                if (op.tabColor !== undefined && op.tabColor !== 'none') color(op.tabColor);
            }
            if (op.range !== undefined && (typeof op.range !== 'string' || !/^[A-Z]{1,3}[1-9][0-9]*(:[A-Z]{1,3}[1-9][0-9]*)?$/.test(op.range))) fail('INVALID_RANGE');
            if (dataValidationOperation(op.op)) validateDataValidation(op);
            if (op.op === 'sort_range') {
                if (typeof op.hasHeader !== 'boolean' || !Array.isArray(op.keys) || !op.keys.length || op.keys.length > 3) fail('INVALID_SORT');
                op.keys.forEach(function (key) {
                    if (!key || typeof key !== 'object' || Object.keys(key).some(function (k) { return k !== 'column' && k !== 'order'; })
                            || !['ascending', 'descending'].includes(key.order)) fail('INVALID_SORT');
                    columnIndex(key.column);
                });
            }
            if (chartOperations.includes(op.op)) validateChart(op);
        }
        // Native XLSX data validation (OnlyOffice 7.0.1 build 37).
        var validationTypes = { none:'None', list:'List', whole:'Whole', decimal:'Decimal', date:'Date',
            textLength:'TextLength', custom:'Custom', time:'Time' };
        var validationOperators = { between:'Between', notBetween:'NotBetween', equal:'Equal', notEqual:'NotEqual',
            lessThan:'LessThan', lessThanOrEqual:'LessThanOrEqual', greaterThan:'GreaterThan', greaterThanOrEqual:'GreaterThanOrEqual' };
        var validationStyles = { stop:'Stop', warning:'Warning', information:'Information' };
        function dataValidationOperation(op) {
            return op === 'set_data_validation' || op === 'remove_data_validation';
        }
        function validationEnum(values, sdkEnum, code) {
            return Object.keys(values).find(function (key) { return sdkEnum[values[key]] === code; });
        }
        function validateDataValidation(op) {
            if (op.op === 'remove_data_validation') return;
            var rule = op.rule, fields = ['type', 'items', 'sourceRange', 'operator', 'formula1', 'formula2',
                'allowBlank', 'inCellDropdown', 'inputMessage', 'errorAlert'];
            function object(value, keys) {
                return value && typeof value === 'object' && !Array.isArray(value)
                    && Object.keys(value).every(function (key) { return keys.includes(key); });
            }
            function expression(value) { return typeof value === 'string' && value.length <= 8193 && value[0] === '=' && value.slice(1).trim(); }
            function bound(value) { return Number.isFinite(value) || expression(value); }
            function boolean(value) { return value === undefined || typeof value === 'boolean'; }
            function text(value, limit) { return value === undefined || typeof value === 'string' && value.length <= limit; }
            if (!object(rule, fields) || !['list', 'whole', 'decimal', 'date', 'textLength', 'custom'].includes(rule.type)
                    || !boolean(rule.allowBlank) || !boolean(rule.inCellDropdown)) fail('INVALID_DATA_VALIDATION');
            if (rule.inputMessage !== undefined && (!object(rule.inputMessage, ['show', 'title', 'text'])
                    || !boolean(rule.inputMessage.show) || !text(rule.inputMessage.title, 32) || !text(rule.inputMessage.text, 255))) fail('INVALID_DATA_VALIDATION');
            if (rule.errorAlert !== undefined && (!object(rule.errorAlert, ['show', 'style', 'title', 'text'])
                    || !boolean(rule.errorAlert.show) || !text(rule.errorAlert.title, 32) || !text(rule.errorAlert.text, 255)
                    || rule.errorAlert.style !== undefined && !Object.hasOwnProperty.call(validationStyles, rule.errorAlert.style))) fail('INVALID_DATA_VALIDATION');
            if (rule.type === 'list') {
                if (rule.operator !== undefined || rule.formula1 !== undefined || rule.formula2 !== undefined
                        || (rule.items === undefined) === (rule.sourceRange === undefined)) fail('INVALID_DATA_VALIDATION');
                if (rule.items !== undefined && (!Array.isArray(rule.items) || !rule.items.length || rule.items.some(function (item) {
                    return typeof item !== 'string' || !item.length || item[0] === ' ' || item.includes(',')
                        || Array.from(item).some(function (character) { return character.charCodeAt(0) < 32; });
                }) || rule.items.join(',').length > 255)) fail('INVALID_DATA_VALIDATION_LIST');
                if (rule.sourceRange !== undefined && (typeof rule.sourceRange !== 'string' || !rule.sourceRange || rule.sourceRange.length > 128)) fail('INVALID_DATA_VALIDATION_SOURCE');
            } else if (rule.items !== undefined || rule.sourceRange !== undefined || rule.inCellDropdown !== undefined) {
                fail('INVALID_DATA_VALIDATION');
            } else if (rule.type === 'custom') {
                if (rule.operator !== undefined || rule.formula2 !== undefined || !expression(rule.formula1)) fail('INVALID_DATA_VALIDATION_FORMULA');
            } else {
                var pair = rule.operator === 'between' || rule.operator === 'notBetween';
                if (!Object.hasOwnProperty.call(validationOperators, rule.operator) || !bound(rule.formula1)
                        || (pair ? !bound(rule.formula2) : rule.formula2 !== undefined)) fail('INVALID_DATA_VALIDATION_BOUNDS');
                [rule.formula1, rule.formula2].forEach(function (value) {
                    if (typeof value === 'number' && (rule.type === 'date' && (value < 0 || value > (window.AscCommon.zqa ? 2957003 : 2958465))
                            || rule.type === 'textLength' && (value < 0 || value >= 1e10))) fail('INVALID_DATA_VALIDATION_BOUNDS');
                });
                if (Number.isFinite(rule.formula1) && Number.isFinite(rule.formula2) && rule.formula1 > rule.formula2) fail('INVALID_DATA_VALIDATION_BOUNDS');
            }
        }
        function validationSource(target, source) {
            var separator = source.lastIndexOf('!'), owner = target, address = source;
            if (separator >= 0) {
                var name = source.slice(0, separator);
                if (/^'(?:[^']|'')+'$/.test(name)) name = name.slice(1, -1).split("''").join("'");
                else if (!name || name.includes("'") || name.includes('[')) fail('INVALID_DATA_VALIDATION_SOURCE');
                owner = sheet(name);
                address = source.slice(separator + 1);
            }
            var bounds = range(owner, address, false).Zh.Gb;
            if (bounds.ya !== bounds.Wa && bounds.za !== bounds.Za) fail('INVALID_DATA_VALIDATION_SOURCE');
            return (separator < 0 ? '' : "'" + owner.GetName().split("'").join("''") + "'!") + absoluteRange(addressOf(bounds));
        }
        function validationFormula(model, text, bounds) {
            var parsed = new sdk.NDa(text, new sdk.JGb(model, bounds.ya, bounds.za), model);
            if (!parsed.parse(false, false, new sdk.I3b())) fail('INVALID_DATA_VALIDATION_FORMULA');
            return parsed;
        }
        function validationSpec(target, bounds, rule) {
            var input = rule.inputMessage || {}, error = rule.errorAlert || {};
            function formula(value) {
                if (value === undefined) return null;
                if (typeof value === 'number') return String(value);
                return validationFormula(target.Hb, value.slice(1), bounds).OQ();
            }
            var first = rule.type === 'list'
                ? rule.items ? '"' + rule.items.join(',').split('"').join('""') + '"' : validationSource(target, rule.sourceRange)
                : formula(rule.formula1);
            return { type:rule.type, operator:rule.operator || null, formula1:first, formula2:formula(rule.formula2),
                allowBlank:rule.allowBlank !== false, inCellDropdown:rule.inCellDropdown !== false,
                inputMessage:{ show:input.show === undefined ? Boolean(input.title || input.text) : input.show, title:input.title || null, text:input.text || null },
                errorAlert:{ show:error.show !== false, style:error.style || 'stop', title:error.title || null, text:error.text || null } };
        }
        function validationDescribe(native) {
            var type = validationEnum(validationTypes, window.Asc.c_oAscEDataValidationType, native.asc_getType());
            function formula(value) { var text = value && value.asc_getValue(); return text == null ? null : String(text); }
            return { ranges:native.Lf.map(addressOf), imeMode:native.imeMode, rule:{ type:type,
                operator:['list', 'custom', 'none'].includes(type) ? null : validationEnum(validationOperators, window.Asc.EDataValidationOperator, native.asc_getOperator()),
                formula1:formula(native.asc_getFormula1()), formula2:formula(native.asc_getFormula2()),
                allowBlank:native.asc_getAllowBlank(), inCellDropdown:!native.asc_getShowDropDown(),
                inputMessage:{ show:native.asc_getShowInputMessage(), title:native.asc_getPromptTitle() || null, text:native.asc_getPrompt() || null },
                errorAlert:{ show:native.asc_getShowErrorMessage(), style:validationEnum(validationStyles, window.Asc.c_oAscEDataValidationErrorStyle, native.asc_getErrorStyle()),
                    title:native.asc_getErrorTitle() || null, text:native.asc_getError() || null } } };
        }
        function validationNative(model, boxes, state) {
            var rule = state.rule, props = new sdk.K7b();
            props.Lf = boxes;
            props.imeMode = state.imeMode;
            props.asc_setType(window.Asc.c_oAscEDataValidationType[validationTypes[rule.type]]);
            if (rule.operator !== null) props.asc_setOperator(window.Asc.EDataValidationOperator[validationOperators[rule.operator]]);
            [rule.formula1, rule.formula2].forEach(function (text, i) {
                if (text === null) return;
                var expr = new window.Asc.CDataFormula();
                expr.asc_setValue(text);
                if (i === 0) props.asc_setFormula1(expr); else props.asc_setFormula2(expr);
            });
            props.asc_setAllowBlank(rule.allowBlank);
            // In OOXML showDropDown=true suppresses the arrow.
            props.asc_setShowDropDown(!rule.inCellDropdown);
            props.asc_setShowInputMessage(rule.inputMessage.show);
            props.asc_setPromptTitle(rule.inputMessage.title);
            props.asc_setPrompt(rule.inputMessage.text);
            props.asc_setShowErrorMessage(rule.errorAlert.show);
            props.asc_setErrorStyle(window.Asc.c_oAscEDataValidationErrorStyle[validationStyles[rule.errorAlert.style]]);
            props.asc_setErrorTitle(rule.errorAlert.title);
            props.asc_setError(rule.errorAlert.text);
            props.dZ(model);
            return props;
        }
        function validationRules(target) { return target.Hb.iz ? target.Hb.iz.elems : []; }
        function validationIntersect(boxes, footprint) {
            return boxes.some(function (b) { return footprint.some(function (area) { return b.Lt(area); }); });
        }
        function validationKey(state) {
            return JSON.stringify(canonical([state.ranges.slice().sort(), state.imeMode, state.rule]));
        }
        function validationKeys(states) { return states.map(validationKey).sort(); }
        function validationExpected(target, states) {
            return signature({ sheet:{id:'validation'}, address:'state', content:validationKeys(states) }).replace('xlsx-v1:', 'xlsx-validation-v1:');
        }
        function validationPublic(states) {
            return states.map(function (state) { return { ranges:state.ranges.slice().sort(), rule:state.rule }; });
        }
        function validationRead(target, bounds) {
            return validationRules(target).filter(function (rule) { return rule.Lt(bounds); }).map(validationDescribe);
        }
        function readDataValidations(target, selected, result) {
            var bounds = selected.Zh.Gb, rules = validationRules(target), states = rules.map(validationDescribe);
            result.dataValidations = validationPublic(states.filter(function (_, i) { return rules[i].Lt(bounds); }));
            result.validationExpected = validationExpected(target, states);
        }
        function validationAnchor(boxes) {
            // Match the minimum row and column used by the SDK for relative custom formulas.
            var row = boxes[0].ya, col = boxes[0].za;
            boxes.slice(1).forEach(function (b) { if (b.ya < row) row = b.ya; else col = Math.min(col, b.za); });
            return { ya:row, za:col };
        }
        function validationClip(target, native, bounds, original) {
            var boxes = native.Lf.flatMap(function (box) {
                var overlap = box.Lt(bounds);
                return overlap ? overlap.xga(box) : [box];
            });
            if (!boxes.length) return null;
            var rule = original.rule;
            if (rule.type === 'custom' && rule.formula1 !== null) {
                var from = validationAnchor(native.Lf), to = validationAnchor(boxes);
                if (from.ya !== to.ya || from.za !== to.za) {
                    var parsed = validationFormula(target.Hb, rule.formula1, from);
                    parsed.Pna(new window.AscCommon.nl(to.ya - from.ya, to.za - from.za), null, true);
                    rule = Object.assign({}, rule, { formula1:parsed.OQ() });
                }
            }
            return { ranges:boxes.map(addressOf), imeMode:original.imeMode, rule:rule };
        }
        function validationBounds(target, state) {
            return state.ranges.map(function (address) { return range(target, address, false).Zh.Gb.clone(); });
        }
        function validationTransaction(target, callback) {
            var history = window.AscCommon.History, view = activeView();
            history.kg(); history.Qp();
            try { callback(); } finally { history.Eo(); }
            if (view && view.model === target.Hb) { view.Td.trigger('selectionChanged'); view.Ed(); }
        }
        function applyDataValidation(op, resolved, summarize) {
            var target = resolved.target, model = target.Hb, bounds = resolved.selected.Zh.Gb, address = addressOf(bounds);
            var live = validationRules(target);
            if (model.TJ()) fail('SHEET_PROTECTED');
            // A cut can change the ranges and formula anchor of the entire original rule.
            // Include overlapping rules when comparing the proposed validation state.
            var footprint = [bounds], covered = new Set();
            var found;
            do {
                found = false;
                live.forEach(function (rule) {
                    if (covered.has(rule) || !validationIntersect(rule.Lf, footprint)) return;
                    covered.add(rule); footprint = footprint.concat(rule.Lf); found = true;
                });
            } while (found);
            var before = [], after = [], changes = [];
            live.forEach(function (rule) {
                if (!covered.has(rule)) return;
                var previous = validationDescribe(rule);
                before.push(previous);
                if (rule.Lt(bounds)) {
                    var rest = validationClip(target, rule, bounds, previous);
                    changes.push({ previous:rule, next:rest });
                    if (rest) after.push(rest);
                } else after.push(previous);
            });
            var inserted = op.op === 'set_data_validation' ? { ranges:[address], imeMode:0, rule:validationSpec(target, bounds, op.rule) } : null;
            if (inserted) after.push(inserted);
            var patch = { range:address, before:before, after:after };
            if (JSON.stringify(validationKeys(before)) !== JSON.stringify(validationKeys(after))) {
                changes.forEach(function (change) {
                    if (change.next) change.next = validationNative(model, validationBounds(target, change.next), change.next);
                });
                var wanted = inserted && validationNative(model, [bounds.clone()], inserted);
                validationTransaction(target, function () {
                    changes.forEach(function (change) {
                        if (change.next) model.iz.change(model, change.previous, change.next, true);
                        else model.iz.delete(model, change.previous.Ya, true);
                    });
                    if (wanted) model.IVc(wanted, true);
                });
                summarize(patch);
            }
            return { range:address, dataValidations:validationPublic(validationRead(target, bounds)),
                ...(inserted ? {} : deletion('dataValidations', address)) };
        }
        function describeDataValidation(patch) {
            var remove = patch.action === 'remove_data_validation';
            return { sheet:patch.sheet, address:patch.range, label:patch.range + ' · 数据验证',
                before:patch.before.length ? '已有验证规则' : '没有验证规则', after:remove ? '已移除范围内的验证规则' : '已设置原生验证规则' };
        }
        function structureTarget(op) {
            if (['add_sheet', 'set_workbook_protection'].includes(op.op)) return sheetView(Api.GetActiveSheet());
            var target = sheet(op.sheet, op.sheetId);
            if (op.op === 'set_cell_hyperlink' || noteOps.includes(op.op)) return { target:target, selected:range(target, op.cell, true) };
            if (dataValidationOperation(op.op)) return { target:target, selected:range(target, op.range, false) };
            if (op.op === 'sort_range' || op.op === 'merge_cells' || rangeEditOps.includes(op.op)) {
                var selected = range(target, op.range, false), b = selected.Zh.Gb;
                if ((b.Wa - b.ya + 1) * (b.Za - b.za + 1) > 1000) fail('RANGE_TOO_LARGE');
                return { target: target, selected: selected };
            }
            return { target: target, selected: target.GetRangeByNumber(0, 0) };
        }
        function showSheet(target) {
            Api.asc_showWorksheet(target.GetIndex());
            var view = activeView();
            if (!view || view.model !== target.Hb || Api.GetActiveSheet().Hb !== target.Hb) fail('CONFLICT_OR_BUSY');
            return view;
        }
        function nativeStep(callback) {
            // Native commands that cannot acquire a lock or validate their input report only via UI events.
            var history = window.AscCommon.History, before = history.Na;
            callback();
            if (history.Na === before && !(history.Rl[history.Na] && history.Rl[history.Na].ud.length)) fail('STRUCTURE_NOT_APPLIED');
        }
        function rangeStates(target, selected) {
            var b = selected.Zh.Gb, states = [];
            for (var row = b.ya; row <= b.Wa; row++) for (var col = b.za; col <= b.Za; col++) states.push(snapshot(target, target.GetRangeByNumber(row, col)));
            return states;
        }
        function cellPatches(target, selected, before) {
            var patches = [];
            rangeStates(target, selected).forEach(function (after, index) {
                if (signature(before[index]) !== signature(after)) patches.push({ kind: 'spreadsheet-cell-v1', before: before[index], after: after });
            });
            return patches;
        }
        function visitRangeCells(model, bounds, visit) {
            return model.Fi(bounds.ya, bounds.za, bounds.Wa, bounds.Za).Vy(visit);
        }
        function rangeEditExpected() {
            var total = 0, content = new Map();
            for (var target of Api.GetSheets()) {
                var model = target.Hb, cells = [];
                if (model.H3() > 10000) return null;
                if (visitRangeCells(model, wholeSheet(), function (raw) {
                    if (raw.rj()) return;
                    if (++total > 10000) return true;
                    var state = snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd));
                    if (state.content || state.style || state.hyperlink) cells.push([raw.Uc, raw.bd, cellExpected(state)]);
                })) return null;
                content.set(identity(target).id, cells);
            }
            var value = signature({ sheet:{id:'workbook'}, address:'cell ranges', content:Array.from(content) });
            var reads = window.docsysRangeEditReads || (window.docsysRangeEditReads = new Map());
            if (!reads.has(value) && reads.size >= 16) reads.delete(reads.keys().next().value);
            reads.set(value, content);
            return value;
        }
        function rangeEditMatches(op, resolved) {
            var read = window.docsysRangeEditReads?.get(op.expected);
            if (!read) return false;
            var areas = rangeEditPlan(op, resolved).areas;
            return areas.every(function (area) {
                var cells = read.get(identity(area.target).id);
                if (!cells) return false;
                var before = cells.filter(function (entry) { return area.bounds.contains(entry[1],entry[0]); }).map(function (entry) { return entry[2]; });
                var after = Array.from(rangeEditStates([area],false).values(),cellExpected);
                return JSON.stringify(before.sort()) === JSON.stringify(after.sort());
            });
        }
        function findWorkbook(query) {
            var asc = window.Asc, options = new asc.asc_CFindOptions(), matches = [];
            var lookIn = query.lookIn || 'formulas';
            options.asc_setFindWhat(query.text);
            options.asc_setIsMatchCase(query.matchCase === true);
            options.asc_setIsWholeCell(query.wholeCell === true);
            options.asc_setScanOnOnlySheet(false);
            options.asc_setLookIn(lookIn === 'values' ? asc.c_oAscFindLookIn.Value : asc.c_oAscFindLookIn.Formulas);
            Api.GetSheets().forEach(function (target) {
                var model = target.Hb;
                // Re-run the native search, including sheets hidden from the interactive Find dialog.
                model.e0 = null;
                model.LPe(options);
                Object.entries(model.e0.$7a.values).forEach(function (row) {
                    Object.keys(row[1]).forEach(function (col) {
                        var cell = target.GetRangeByNumber(+row[0], +col), state = snapshot(target, cell);
                        matches.push({ target:target, cell:cell, state:state, text:lookIn === 'values' ? cell.Zh.xb() : cell.Zh.gpb() });
                    });
                });
            });
            var expected = signature({ sheet:{id:'workbook', name:'workbook'}, address:'find', content:[query.text, !!query.matchCase, !!query.wholeCell, lookIn,
                matches.map(function (match) { return [signature(match.state), match.text]; })] });
            return { matches:matches, options:options, result:{ matches:matches.slice(0, 1000).map(function (match) {
                return { sheet:match.state.sheet.name, sheetId:match.state.sheet.id, cell:match.state.address, text:clip(match.text, 160) };
            }), expected:expected, totalMatches:matches.length, truncated:matches.length > 1000, untrustedContent:true } };
        }
        function replaceMatches(op) {
            var found = findWorkbook(op.find), matches = found.matches;
            if (op.matchCells) {
                var selected = new Set(op.matchCells.map(function (item) { return item.sheetId + ':' + item.cell; }));
                matches = matches.filter(function (match) { return selected.has(match.state.sheet.id + ':' + match.state.address); });
                if (matches.length !== selected.size) fail('FIND_MATCH_NOT_FOUND');
            }
            if (matches.length > 1000) fail('REPLACE_TOO_LARGE');
            matches.forEach(function (match) {
                var model = match.target.Hb, bounds = match.cell.Zh.Gb, state = match.state;
                // Native Replace flattens rich text and edits array/pivot outputs as ordinary cells.
                var value = unpack(state.content.value);
                if (state.content.array || value.vn && value.vn.length > 1
                        || model.Xo.some(function (pivot) { return pivot.gw().Lt(bounds); })
                        || model.Fh.some(function (table) { return table.ac.Lt(bounds) && (table.uhb() && bounds.ya === table.ac.ya || table.HDa() && bounds.ya === table.ac.Wa); }))
                    fail('REPLACE_CELL_STRUCTURE');
                if (op.find.lookIn === 'values' && state.content.formula) fail('REPLACE_FORMULA_VALUE');
                if (model.TJ() && (model.wWb(bounds) || model.eFc(bounds, true))) fail('CELL_LOCKED');
            });
            var options = found.options, summaries = [], written = [], resized = [];
            // Use the worksheet editor's Replace cell writer under the batch lock. Its
            // UI wrapper schedules asynchronous per-cell locks and depends on a dialog.
            var literal = op.find.text.split('').map(function (char) {
                return '^$.*+?()[]{}|'.includes(char) || char.charCodeAt(0) === 92 ? String.fromCharCode(92) + char : char;
            }).join('');
            options.sUg = new RegExp(literal, options.SKa ? 'g' : 'gi');
            try {
                matches.forEach(function (match) {
                    var raw = match.cell.Zh, view = activeViewFor(match.target), native = view.fUa(raw.Gb.za, raw.Gb.ya);
                    var text = native.gpb(), next = op.find.wholeCell ? op.replacement : text.replace(options.sUg, function () { return op.replacement; });
                    if (text === next) return;
                    var part = new sdk.Srb({ text:next, format:native.I1b()[0].format.clone() });
                    written.push(match);
                    if (!view.zch(native, [part], undefined, true, true)) fail('REPLACE_NOT_APPLIED');
                    // The Replace writer materializes an explicit default style on plain text.
                    // Preserve the original direct style, including cells with no explicit style.
                    var after = snapshot(match.target, match.cell);
                    if (JSON.stringify(after.style) !== JSON.stringify(match.state.style)) {
                        raw.Pk(unpack(match.state.style));
                        after = snapshot(match.target, match.cell);
                    }
                    summaries.push({ kind:'spreadsheet-cell-v1', before:match.state, after:after });
                });
                written.forEach(function (match) { fitNumericCells(match.target, match.cell.Zh.Gb, resized); });
            } catch (error) {
                rollbackAutoWidths(resized);
                written.reverse().forEach(function (match) { restore(match.cell, match.state, snapshot(match.target, match.cell)); });
                throw error;
            }
            var last = written[written.length - 1];
            return { summaries:summaries.concat(resized), observed:last && { target:last.target, selected:last.cell }, receipt:{
                matchedCount:matches.length, replacedCount:summaries.length, affectedCells:summaries.map(function (patch) {
                    return { sheetId:patch.after.sheet.id, address:patch.after.address, expected:cellExpected(patch.after) };
                }) } };
        }
        function rangeArea(target, bounds) { return { target:target, bounds:bounds }; }
        function rangeEditGuard(area) {
            var model = area.target.Hb, b = area.bounds;
            if (model.TJ()) fail('RANGE_EDIT_PROTECTED');
            if (model.vC.get(b).all.length) fail('RANGE_EDIT_MERGED');
            if (model.Fh.some(function (table) { return table.ac.Lt(b); }) || model.Wi && model.Wi.ac.Lt(b)) fail('RANGE_EDIT_TABLE');
            if (model.NHb(b) || model.khb(b) || model.Fi(b.ya, b.za, b.Wa, b.Za).Vy(function (raw) {
                return raw.$K() && raw.tq.Oh ? true : undefined;
            })) fail('RANGE_EDIT_ARRAY');
        }
        function rangeEditStates(areas, includeFormulas) {
            var states = new Map();
            function capture(target, raw) {
                var state = snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd));
                if (state.content || state.style || state.hyperlink) states.set(JSON.stringify([state.sheet.name, state.address]), state);
            }
            areas.forEach(function (area) {
                visitRangeCells(area.target.Hb, area.bounds, function (raw) { capture(area.target, raw); });
            });
            if (includeFormulas) Api.GetSheets().forEach(function (target) {
                visitRangeCells(target.Hb, wholeSheet(), function (raw) { if (raw.$K()) capture(target, raw); });
            });
            return states;
        }
        function guardRangeEditObjects(op, plan) {
            var source = plan.areas[0], model = source.target.Hb, bounds = source.bounds;
            var hasNotes = function (box) {
                return model.NQ.some(function (note) {
                    return !note.asc_getDocumentFlag() && box.contains(note.bd, note.Uc);
                });
            };
            // Save replay leaves links behind on cut/shift and leaves notes and rules behind on shift.
            // Fill omits seed notes and leaves destination notes behind. Full paste duplicates rule priorities.
            var fullPaste = op.op === 'copy_range' && op.pasteMode === 'all';
            if ((plan.shift || plan.cut) && (model.FI.get(bounds).all.length || chartSourcesIntersect(model, bounds))
                    || (plan.shift || plan.seed) && hasNotes(bounds)
                    || (plan.shift || fullPaste) && model.TF.some(function (rule) {
                        return rule.Lf.some(function (box) { return box.Lt(bounds); });
                    })) fail('RANGE_EDIT_OBJECT');
        }
        function clipboardPaste(source, target, bounds, op) {
            var clipboard = sdk.Hmb.i6a, special = window.AscCommon.Vh, asc = window.Asc;
            // The clipboard writer serializes the active sheet even with an explicit range.
            showSheet(source);
            var carrier = sdk.Hmb.Hcg.WUg(source.Hb, null, bounds);
            var book = new sdk.Eob();
            book.pb = Api.fk.pb;
            clipboard.bH();
            clipboard.vch(carrier.slice('xslData;'.length), book);
            var view = showSheet(target);
            target.GetRange(op.destination).Select();
            var modes = { all:'paste', values:'pasteOnlyValues', formats:'pasteOnlyFormating', formulas:'pasteOnlyFormula' };
            special.Wfa = true;
            special.uS = new asc.SpecialPasteProps();
            special.uS.asc_setProps(asc.c_oSpecialPasteProps[modes[op.pasteMode]]);
            special.uS.asc_setTranspose(op.transpose === true);
            var nativeSheet = book.vi[0], destination = view.jyg(nativeSheet, true)[0];
            try {
                // The native paste worker is synchronous once fonts and locks are already available.
                var history = window.AscCommon.History;
                history.kg(); history.Qp();
                view.Fbi(false, {data:nativeSheet, bTe:true}, true, [destination]);
            } finally { if (special.Wfa) special.f8(); }
        }
        function rangeEditPlan(op, resolved) {
            var target = resolved.target, model = target.Hb, b = resolved.selected.Zh.Gb;
            var asc = window.Asc, kind = op.op, shift = kind === 'insert_cells' || kind === 'delete_cells', cut = kind === 'cut_range';
            var areas, destination = target, changed = b, seed, vertical, offset;
            if (shift) {
                vertical = ['down', 'up'].includes(op.shift);
                changed = new asc.Range(b.za, b.ya, vertical ? b.Za : 16383, vertical ? 1048575 : b.Wa);
                areas = [rangeArea(target, changed)];
            } else if (kind === 'fill_series') {
                seed = range(target, op.seedRange, false).Zh;
                var s = seed.Gb;
                vertical = b.Za === s.Za && b.Wa > s.Wa;
                if (b.za !== s.za || b.ya !== s.ya || !vertical && !(b.Wa === s.Wa && b.Za > s.Za)) fail('INVALID_FILL_RANGE');
                offset = vertical ? b.Wa - s.ya : b.Za - s.za;
                changed = new asc.Range(vertical ? s.za : s.Za + 1, vertical ? s.Wa + 1 : s.ya, b.Za, b.Wa);
                areas = [rangeArea(target, b)];
            } else {
                destination = sheet(undefined, op.destinationSheetId);
                var start = range(destination, op.destination, true).Zh.Gb;
                var width = b.Za - b.za, height = b.Wa - b.ya;
                if (op.transpose) { var swapped = width; width = height; height = swapped; }
                if (start.za + width > 16383 || start.ya + height > 1048575) fail('INVALID_RANGE');
                changed = new asc.Range(start.za, start.ya, start.za + width, start.ya + height);
                areas = [rangeArea(target, b), rangeArea(destination, changed)];
                if (destination.Hb === model && b.Lt(changed)) fail('RANGE_EDIT_OVERLAP');
            }
            return { areas:areas, destination:destination, changed:changed, seed:seed, vertical:vertical, offset:offset, shift:shift, cut:cut };
        }
        function applyRangeEdit(op, resolved, summarize, summaries) {
            var target = resolved.target, model = target.Hb, selected = resolved.selected, b = selected.Zh.Gb;
            var asc = window.Asc, kind = op.op;
            var edit = rangeEditPlan(op, resolved), plan;
            var {areas, destination, changed, seed, vertical, offset, shift, cut} = edit;
            areas.forEach(rangeEditGuard);
            guardRangeEditObjects(op, edit);
            if (cut && destination.Hb !== model && crossSheetCutReferences(target, destination, b)) fail('RANGE_EDIT_CROSS_REFERENCE');
            if (seed) {
                plan = seed.LRe(vertical, offset);
                if (!plan) fail('INVALID_FILL_RANGE');
            }
            var before = rangeEditStates(areas, shift || cut);
            var history = window.AscCommon.History, index = history.Na;
            var count = history.Rl[index] ? history.Rl[index].ud.length : 0;
            if (shift) {
                showSheet(target); selected.Select();
                if (kind === 'insert_cells') Api.asc_insertCells(vertical ? asc.c_oAscInsertOptions.InsertCellsAndShiftDown : asc.c_oAscInsertOptions.InsertCellsAndShiftRight);
                else Api.asc_deleteCells(vertical ? asc.c_oAscDeleteOptions.DeleteCellsAndShiftTop : asc.c_oAscDeleteOptions.DeleteCellsAndShiftLeft);
            } else if (cut) {
                var from = showSheet(target);
                var to = destination === target ? from : showSheet(destination);
                if (model.ZSg(b, changed, false, destination.Hb) !== asc.Gf.Dd.ap) fail('RANGE_EDIT_NOT_APPLIED');
                from.l_g(b, changed, undefined, from === to ? undefined : to);
            } else if (seed) {
                var view = showSheet(target);
                history.kg(); history.Qp();
                try {
                    sdk.sv(false, function () { seed.Uqh(op.fillMode === 'repeat', vertical, offset, plan); });
                    model.Imd(changed);
                } finally { history.Eo(); }
                view.adb(changed); view.Ed();
            } else clipboardPaste(target, destination, b, op);
            if (!(history.Rl[history.Na] && (history.Na !== index || history.Rl[index].ud.length > count))) fail('RANGE_EDIT_NOT_APPLIED');

            var after = rangeEditStates(areas, shift || cut), patches = [];
            function blankLike(state) {
                return Object.assign({}, state, { content:null, style:null, effective:null, hyperlink:null });
            }
            new Set(Array.from(before.keys()).concat(Array.from(after.keys()))).forEach(function (key) {
                var old = before.get(key), next = after.get(key);
                if (!next) {
                    var owner = Api.GetSheet(old.sheet.name);
                    next = snapshot(owner, range(owner, old.address, true));
                }
                if (!old) old = blankLike(next);
                if (canonicalCellSignature(old) !== canonicalCellSignature(next)) patches.push({ before:old, after:next });
            });
            // Shift/copy/cut/fill moves are fully reversible through per-address cell states.
            patches.forEach(function (change) { summaries.push({ kind: 'spreadsheet-cell-v1', before: change.before, after: change.after }); });
            if (shift) {
                changed = b.clone();
                patches.forEach(function (change) {
                    var state = change.after, row = rowNumber(state.address), col = columnIndex(state.address.replace(/[0-9]+$/, ''));
                    if (state.sheet.name === target.GetName() && areas[0].bounds.contains(col, row)) {
                        changed.Wa = Math.max(changed.Wa, row);
                        changed.Za = Math.max(changed.Za, col);
                    }
                });
            }
            var address = addressOf(changed), resultRange = range(destination, address, false);
            var affectedRanges = [{sheetId:identity(destination).id, range:address}];
            if (cut) affectedRanges.unshift({sheetId:identity(target).id, range:addressOf(b)});
            summarize({ range:addressOf(b),
                destinationSheet:destination.GetName(), destinationRange:address });
            if (seed) fitNumericCells(target, changed, summaries);
            var observed = shift ? resolved : { target:destination, selected:resultRange };
            return { summaries:summaries, observed:observed, receipt:{ range:addressOf(b), affectedRanges:affectedRanges,
                destinationSheetId:identity(destination).id, destinationRange:address, affectedCells:patches.map(function (change) {
                    var state = change.after;
                    return { sheetId:state.sheet.id, address:state.address, expected:cellExpected(state) };
                }), ...(kind === 'delete_cells' ? deletion('cells', addressOf(b)) : {}) } };
        }
        function crossSheetCutReferences(source, destination, bounds) {
            // This build can leave a destination-sheet formula qualified with the old sheet after a cut.
            return destination.Hb.Fi(0, 0, 1048575, 16383).Vy(function (raw) {
                if (!raw.$K() || !raw.Ps().includes('!')) return;
                var parsed = new sdk.NDa(raw.Ps(), null, destination.Hb);
                if (parsed.parse() && parsed.Dr.some(function (item) {
                    return item && item.loa && item.loa() === source.Hb && item.wD && item.wD().Lt(bounds);
                })) return true;
            });
        }
        function sortNotes(target, bounds) {
            return target.Hb.NQ.filter(function (note) {
                return !note.asc_getDocumentFlag() && bounds.contains(note.bd, note.Uc);
            }).map(function (note) { return [a1(note.Uc, note.bd), noteProof(noteState(note))]; }).sort();
        }
        function recordSortedFormulas(target, bounds, moves) {
            // Save replay reparses formula history. Store rebased formulas at their final addresses.
            var model = target.Hb;
            moves.forEach(function (move) {
                model.Fi(move.to,bounds.za,move.to,bounds.Za).Vy(function (cell) {
                    if (!cell.$K()) return;
                    var state = cell.CR(), box = new window.Asc.Range(cell.bd,cell.Uc,cell.bd,cell.Uc);
                    AscCommon.History.ia(sdk.$E,window.AscCH.DUa,model.Cd(),box,new sdk.zah(cell.Uc,cell.bd,state,state));
                });
            });
        }
        function cfColor(value) {
            var c = new window.Asc.asc_CColor(), rgb = color(value);
            c.asc_putR(rgb.xK()); c.asc_putG(rgb.qX()); c.asc_putB(rgb.oX());
            return c;
        }
        function cfStyle(xf, format) {
            if (format.fill !== undefined) xf.asc_setFillColor(cfColor(format.fill));
            if (format.color !== undefined) xf.asc_setFontColor(cfColor(format.color));
            if (format.bold !== undefined) xf.asc_setFontBold(format.bold);
            return xf;
        }
        function cfRule(op, ranges) {
            var rule = new window.Asc.asc_CConditionalFormattingRule(), types = window.Asc.c_oAscCFType, spec = op.rule;
            rule.asc_setType(types[spec.type]);
            rule.Lf = ranges;
            if (spec.type === 'expression' || spec.type === 'cellIs') rule.asc_setValue1(spec.formula1);
            if (spec.type === 'cellIs') {
                rule.asc_setOperator(window.Asc.c_oAscCFOperator[spec.operator]);
                if (spec.formula2 !== undefined) rule.asc_setValue2(spec.formula2);
            }
            if (spec.type === 'containsText') { rule.asc_setOperator(window.Asc.c_oAscCFOperator.containsText); rule.asc_setContainsText(spec.text); }
            if (spec.type === 'top10') { rule.asc_setRank(spec.rank); rule.asc_setBottom(spec.bottom === true); rule.asc_setPercent(spec.percent === true); }
            if (spec.type === 'aboveAverage') {
                rule.asc_setAboveAverage(spec.aboveAverage !== false);
                if (spec.equalAverage !== undefined) rule.asc_setEqualAverage(spec.equalAverage);
                if (spec.standardDeviations !== undefined) rule.asc_setStdDev(spec.standardDeviations);
            }
            function cfvo(type, value) { var item = new window.Asc.asc_CConditionalFormatValueObject(); item.asc_setType(type); if (value !== undefined) item.asc_setVal(value); return item; }
            var cfvoTypes = window.Asc.c_oAscCfvoType;
            if (spec.type === 'colorScale') {
                var scale = new window.Asc.asc_CColorScale(), mid = spec.midColor !== undefined;
                scale.asc_setCFVOs(mid ? [cfvo(cfvoTypes.Minimum), cfvo(cfvoTypes.Percentile, '50'), cfvo(cfvoTypes.Maximum)] : [cfvo(cfvoTypes.Minimum), cfvo(cfvoTypes.Maximum)]);
                scale.asc_setColors(mid ? [cfColor(spec.minColor), cfColor(spec.midColor), cfColor(spec.maxColor)] : [cfColor(spec.minColor), cfColor(spec.maxColor)]);
                rule.asc_setColorScaleOrDataBarOrIconSetRule(scale);
            } else if (spec.type === 'dataBar') {
                var bar = new window.Asc.asc_CDataBar();
                if (bar.asc_setInterfaceDefault) bar.asc_setInterfaceDefault();
                bar.asc_setCFVOs([cfvo(cfvoTypes.AutoMin), cfvo(cfvoTypes.AutoMax)]);
                bar.asc_setColor(cfColor(spec.color));
                rule.asc_setColorScaleOrDataBarOrIconSetRule(bar);
            }
            return rule;
        }
        function conditionalState(rule) {
            return rule ? { proof:ruleBinary(rule, true), descriptor:ruleDescriptor(rule) } : null;
        }
        function conditionalTransaction(target, areas, callback) {
            var history = AscCommon.History, view = Api.zc.Qf(target.GetIndex());
            history.kg(); history.Qp();
            try { callback(); } finally { history.Eo(); }
            target.Hb.qvd();
            areas.forEach(function (area) { view.adb(area); });
            if (view === activeView()) view.Ed();
        }
        function applyConditionalFormat(target, op, summarize) {
            var model = target.Hb, adding = op.op === 'add_conditional_format';
            if (model.TJ()) fail('SHEET_PROTECTED');
            var prior = adding ? null : model.TF.find(function (rule) { return String(rule.id) === op.ruleId; });
            if (!adding && !prior) fail('CONDITIONAL_FORMAT_NOT_FOUND');
            var before = conditionalState(prior), next = null;
            if (op.op !== 'delete_conditional_format') {
                var boxes = op.range === undefined ? prior.Lf.map(function (box) { return box.clone(); }) : [range(target, op.range, false).Zh.Gb.clone()];
                var changeRule = op.rule && (!prior || !sameState(op.rule, before.descriptor.rule));
                next = changeRule ? cfRule(op, boxes) : prior.clone();
                next.Lf = boxes;
                if (prior) {
                    next.id = prior.id;
                    next.priority = prior.priority;
                    next.ZZb = prior.ZZb;
                    next.dQe = prior.dQe;
                    next.Hh = prior.Hh && prior.Hh.clone();
                    if (!op.rule && op.range !== undefined && next.type === window.Asc.c_oAscCFType.containsText && next.text)
                        next.asc_setContainsText(next.text);
                } else next.priority = Math.max.apply(null, [0].concat(model.TF.map(function (rule) { return rule.priority; }))) + 1;
                if (op.format !== undefined && (!prior || !sameState(op.format, before.descriptor.format))) {
                    if (next.asc_getColorScaleOrDataBarOrIconSetRule()) fail('FORMAT_NOT_APPLICABLE');
                    next.asc_setDxf(cfStyle(next.Hh || new window.Asc.asc_CellXfs(), op.format));
                }
                if (prior && ruleBinary(next, true) === before.proof)
                    return { ruleId:String(prior.id), range:before.descriptor.ranges[0], conditionalFormat:ruleEntry(target, prior) };
            }
            conditionalTransaction(target, (prior ? prior.Lf : []).concat(next ? next.Lf : []), function () {
                if (next) model.kJe(next); else model.Iic(prior.id, true);
            });
            var id = (next || prior).id;
            var actual = model.TF.find(function (rule) { return rule.id === id; });
            if (next ? !actual || ruleBinary(actual) !== ruleBinary(next) : !!actual) fail('STRUCTURE_NOT_APPLIED');
            var after = conditionalState(actual);
            summarize({ cfBefore:before, cfAfter:after });
            return { range:(after || before).descriptor.ranges[0],
                ...(actual ? { ruleId:String(id), conditionalFormat:ruleEntry(target, actual) } : deletion('structure.conditionalFormats', id)) };
        }
        function structureApply(op, resolved) {
            var target = resolved.target, model = target.Hb, name = target.GetName(), summaries = [], receipt = {}, observed = null;
            if (op.op === 'move_sheet' || op.op === 'copy_sheet') {
                var lastIndex = Api.GetSheets().length - Number(op.op === 'move_sheet');
                if (!Number.isInteger(op.toIndex) || op.toIndex < 0 || op.toIndex > lastIndex) fail('INVALID_SHEET_INDEX');
            }
            var insertOptions = window.Asc.c_oAscInsertOptions, deleteOptions = window.Asc.c_oAscDeleteOptions;
            function summarize(extra) {
                // sheetId anchors undo records; the sheet name alone breaks when a later op renames it.
                summaries.push(Object.assign({ kind: 'spreadsheet-structure-v1', action: op.op, sheet: target.GetName(), sheetId: identity(target).id }, extra));
            }
            if (protectionOps.includes(op.op)) {
                return { summaries:summaries, receipt:protectionApply(op, target, summarize), observed:resolved };
            }
            if (nativeObjectOp(op.op)) {
                var result = tableOps.includes(op.op) ? tableEdit(op,target,summarize) : pivotEdit(op,target,summarize);
                var descriptor = result.table || result.pivot;
                return {summaries:summaries,receipt:result,observed:descriptor ? {target:target,selected:range(target,descriptor.range,false)} : resolved};
            }
            if (drawingOps.includes(op.op)) return { summaries:summaries, receipt:drawingApply(op, target, summarize), observed:resolved };
            if (rangeEditOps.includes(op.op)) return applyRangeEdit(op, resolved, summarize, summaries);
            if (op.op === 'set_cell_hyperlink') return { summaries:summaries, receipt:applyCellHyperlink(op, resolved, summarize), observed:resolved };
            if (noteOps.includes(op.op)) return { summaries:summaries, receipt:applyCellNote(op, resolved, summarize), observed:resolved };
            if (op.op === 'copy_sheet') guardSheetCopy(target);
            if (dataValidationOperation(op.op)) return { summaries:summaries, receipt:applyDataValidation(op, resolved, summarize), observed:resolved };
            else if (op.op === 'set_filter_criteria' || op.op === 'clear_filter_criteria') {
                var table = op.tableName ? model.Al.JHb(op.tableName) : null;
                if (op.tableName && !table) fail('EXCEL_TABLE_NOT_FOUND');
                var priorFilter = filterState(target,table);
                var columns = applyFilter(target, op, table, priorFilter), nextFilter = filterState(target,table);
                if (JSON.stringify(canonical(priorFilter)) !== JSON.stringify(canonical(nextFilter)))
                    summarize({ before:priorFilter, after:nextFilter, columns:columns, tableName:op.tableName, sheetId:identity(target).id });
                return { summaries:summaries,
                    receipt:{ filter:nextFilter, filteredRowCount:nextFilter.filteredRows.length }, observed:sheetView(target) };
            } else if (op.op === 'set_print_settings') {
                var priorPrint = printSettings(target);
                updatePrintSettings(target, op);
                var nextPrint = printSettings(target);
                if (JSON.stringify(priorPrint) !== JSON.stringify(nextPrint))
                    summarize({ before:priorPrint, after:nextPrint, sheetId:identity(target).id });
                return { summaries:summaries, receipt:{ pageSetup:nextPrint }, observed:sheetView(target) };
            }
            if (op.op === 'insert_rows') {
                guardBand(target, 'row', op.row - 1, op.row + op.count - 2, true);
                if (model.Fh.some(function (table) {
                    return table.ac.ya < op.row - 1 && op.row - 1 <= table.ac.Wa && (table.bda() || table.Bod());
                })) fail('EXCEL_TABLE_ACTIVE_FILTER');
                var calculated = [];
                model.Fh.forEach(function (table) {
                    var first = table.ac.ya + Number(table.uhb()), last = table.ac.Wa - Number(table.HDa());
                    if (op.row - 1 < first || op.row - 1 > last + Number(table.HDa())) return;
                    table.Vo.forEach(function (column,index) {
                        if (!column.Z8a) return;
                        // The cell parser accepts explicit structured references, unlike the column definition's shorthand.
                        var close = String.fromCharCode(92) + ']', implicit = new RegExp('[[]@([[][^' + close + ']+' + close + '|[^' + close + ']+)' + close, 'g');
                        var formula = column.Z8a.replace(/^=/,'').replace(implicit, function (_, header) {
                            return table.gv + '[[#This Row],' + (header.startsWith('[') ? header : '[' + header + ']') + ']';
                        });
                        var col = table.ac.za + index;
                        var parsed = new sdk.NDa(formula, new sdk.JGb(model, op.row - 1, col), model);
                        if (!parsed.parse(false,false,new sdk.I3b())) fail('TABLE_CALCULATED_FORMULA');
                        calculated.push([col,parsed.OQ()]);
                    });
                });
                showSheet(target); target.GetRows(op.row + ':' + (op.row + op.count - 1)).Select();
                nativeStep(function () { Api.asc_insertCells(insertOptions.InsertRows); });
                summarize({ row: op.row, count: op.count });
                calculated.forEach(function (entry) {
                    for (var row = op.row - 1; row < op.row + op.count - 1; row++) {
                        var cell = target.GetRangeByNumber(row,entry[0]), before = snapshot(target,cell);
                        cell.Zh.Fca(new sdk.IVa(entry[1],new sdk.ora()));
                        summaries.push({kind:'spreadsheet-cell-v1',before:before,after:snapshot(target,cell)});
                    }
                });
                Object.assign(receipt, { row: op.row, count: op.count });
            } else if (op.op === 'insert_columns') {
                showSheet(target); target.GetCols(columnLetters(op.column - 1) + ':' + columnLetters(op.column + op.count - 2)).Select();
                nativeStep(function () { Api.asc_insertCells(insertOptions.InsertColumns); });
                summarize({ column: op.column, count: op.count });
                Object.assign(receipt, { column: columnLetters(op.column - 1), count: op.count });
            } else if (op.op === 'delete_columns') {
                var first = op.column - 1, last = first + op.count - 1, deleted = {};
                guardDeletion(target, 'column', first, last);
                visitRangeCells(model, new window.Asc.Range(first, 0, last, 1048575), function (raw) {
                    if (Object.keys(deleted).length === 4) return true;
                    var state = snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd));
                    if (state.content || state.style) deleted[state.address] = state;
                });
                showSheet(target); target.GetCols(columnLetters(first) + ':' + columnLetters(last)).Select();
                nativeStep(function () { Api.asc_deleteCells(deleteOptions.DeleteColumns); });
                summarize({ column:op.column, count:op.count, cells:deleted });
                Object.assign(receipt, { ...deletion('columns', columnLetters(first) + ':' + columnLetters(last)) });
            } else if (op.op === 'add_sheet') {
                Api.asc_showWorksheet(Api.GetSheets().length - 1);
                nativeStep(function () { Api.asc_addWorksheet(op.name); });
                var added = Api.GetSheet(op.name);
                if (!added) fail('STRUCTURE_NOT_APPLIED');
                target = added;
                summarize({ sheet: op.name });
                Object.assign(receipt, { sheetId: identity(added).id, sheet: op.name });
                observed = { target: added, selected: added.GetRangeByNumber(0, 0) };
            } else if (op.op === 'rename_sheet') {
                target.SetName(op.name);
                if (target.GetName() !== op.name) fail('STRUCTURE_NOT_APPLIED');
                summarize({ from: name, to: op.name });
                Object.assign(receipt, { from: name, sheet: op.name });
            } else if (op.op === 'delete_sheet') {
                if (!visibleAfterRemoving(target)) fail('LAST_VISIBLE_SHEET');
                if (chartSourcesIntersect(model, wholeSheet(), model)) fail('UNSUPPORTED_SHEET_REFERENCES');
                var formulas = formulaStates(function (owner) { return owner.Hb === model; }), index = target.GetIndex();
                // Undo capture taken before the deletion; oversized sheets degrade to a blocker.
                var removed = sheetUndoCapture(target);
                deleteSheet(target);
                summarize(Object.assign({ index: index, formulaCount: changedFormulas(formulas).length }, removed ? { removed: removed } : {}));
                receipt = { sheet:name, sheetIndex:index, ...deletion('sheets', identity(target).id) };
                observed = sheetView(Api.GetActiveSheet());
            } else if (op.op === 'move_sheet') {
                var previous = target.GetIndex();
                if (previous === op.toIndex) fail('NO_CHANGE');
                moveSheet(target, op.toIndex);
                summarize({ index: previous, toIndex: op.toIndex, sheetId: identity(target).id });
                receipt = { sheet: name, sheetIndex: target.GetIndex() };
            } else if (op.op === 'copy_sheet') {
                var sourceId = identity(target).id;
                Api.fk.mSe(target.GetIndex(), op.toIndex, op.name);
                target = Api.GetSheet(op.toIndex);
                try {
                    if (target.GetName() !== op.name) target.SetName(op.name);
                    refreshSheetOrder();
                    summarize({ from: name, index: target.GetIndex(), sheetId: identity(target).id, sheet:target.GetName() });
                } catch (error) {
                    deleteSheet(target);
                    throw error;
                }
                receipt = { sourceSheetId: sourceId, sheet: target.GetName(), sheetIndex: target.GetIndex() };
                observed = sheetView(target);
            } else if (op.op === 'set_sheet_properties') {
                var priorProperties = sheetProperties(target), priorTab = pack(model.kv ? model.kv.fea : null);
                if (op.hidden && !priorProperties.hidden && !visibleAfterRemoving(target)) fail('LAST_VISIBLE_SHEET');
                var tab = op.tabColor === undefined ? undefined : op.tabColor === 'none' ? null : pack(color(op.tabColor));
                var tabChanged = tab !== undefined && JSON.stringify(tab) !== JSON.stringify(priorTab);
                if (tabChanged || op.hidden !== undefined && op.hidden !== priorProperties.hidden) {
                    setSheetProperties(target, op.hidden, tabChanged ? tab : undefined);
                    summarize({ before:priorProperties, after:sheetProperties(target), tabBefore:priorTab, tabChanged:tabChanged, sheetId:identity(target).id });
                }
                var nextProperties = sheetProperties(target);
                receipt = Object.assign({ sheet: name, sheetIndex: target.GetIndex(), previousHidden: priorProperties.hidden }, nextProperties);
            } else if (op.op === 'freeze_panes') {
                var prior = sheetFreeze(target), view = Api.zc.Qf(target.GetIndex());
                if (prior.rows === op.rows && prior.columns === op.columns) fail('NO_CHANGE');
                view.jud(op.columns, op.rows);
                var now = sheetFreeze(target);
                if (now.rows !== op.rows || now.columns !== op.columns) fail('STRUCTURE_NOT_APPLIED');
                summarize({ before: prior, after: now });
                Object.assign(receipt, { rows: op.rows, columns: op.columns });
            } else if (op.op === 'set_autofilter') {
                if (model.Wi) fail('AUTOFILTER_EXISTS');
                var wanted = normalRange(target, op.range);
                if (model.Fh.some(function (table) { return table.ac.vr(range(target, wanted, false).Zh.Gb); })) fail('UNSUPPORTED_TABLE');
                showSheet(target); range(target, wanted, false).Select();
                nativeStep(function () { Api.asc_addAutoFilter(null); });
                if (!model.Wi || addressOf(model.Wi.ac) !== wanted) fail('STRUCTURE_NOT_APPLIED');
                summarize({ range: wanted });
                receipt.range = wanted;
            } else if (op.op === 'remove_autofilter') {
                if (!model.Wi) fail('NO_AUTOFILTER');
                if (model.Wi.bda()) fail('AUTOFILTER_ACTIVE');
                var filtered = addressOf(model.Wi.ac);
                showSheet(target);
                nativeStep(function () { model.Al.JTg(model.Wi.ac.clone()); });
                if (model.Wi) fail('STRUCTURE_NOT_APPLIED');
                summarize({ range: filtered });
                Object.assign(receipt, { range:filtered }, deletion('structure.autoFilter', filtered));
            } else if (op.op === 'sort_range') {
                var selected = resolved.selected, b = selected.Zh.Gb, states = rangeStates(target, selected);
                if (model.vC.get(b).all.length) fail('UNSUPPORTED_MERGED_SORT');
                if (states.some(function (state) { return state.content && state.content.array; })) fail('UNSUPPORTED_ARRAY_SORT');
                if (model.khb(b)) fail('PIVOT_SORT_UNSUPPORTED');
                var body = b.clone(); body.ya += Number(op.hasHeader);
                if (model.Fh.some(function (table) {
                    return table.ac.Lt(b) && (body.za !== table.ac.za || body.Za !== table.ac.Za
                        || body.ya !== table.ac.ya + Number(table.uhb()) || body.Wa !== table.ac.Wa - Number(table.HDa()));
                })) fail('TABLE_SORT_RANGE');
                if (states.some(function (state) { return state.hyperlink && state.hyperlink.range; })) fail('MULTICELL_LINK_SORT');
                var settings = new sdk.Ip();
                settings.ac = body;
                settings.Pv = op.keys.map(function (key) {
                    var col = columnIndex(key.column);
                    if (col < body.za || col > body.Za) fail('SORT_KEY_OUTSIDE_RANGE');
                    var condition = new sdk.Tbb();
                    condition.ac = new window.Asc.Range(col, body.ya, col, body.Wa);
                    condition.ica = key.order === 'descending'; condition.EX = window.Asc.MBa.WIg;
                    return condition;
                });
                if (body.ya >= body.Wa) fail('NO_CHANGE');
                var sorted = model.Fi(body.ya,body.za,body.Wa,body.Za).sort(null,null,null,false,false,settings);
                if (!sorted) fail('NO_CHANGE');
                activeViewFor(target).YO.k1e(sorted);
                recordSortedFormulas(target, body, sorted.Xdd);
                refreshNativeObject(target,body);
                var moved = new Set(sorted.Xdd.map(function (move) { return move.to; }));
                var cells = rangeStates(target, selected).flatMap(function (after, index) {
                    return moved.has(rowNumber(after.address)) ? [{before:states[index],after:after}] : [];
                });
                summarize({ range:addressOf(body), movedRows:sorted.Xdd.length });
                receipt.range = addressOf(b);
                receipt.changedCells = cells.filter(function (change) { return signature(change.before) !== signature(change.after); }).length;
            } else if (op.op === 'merge_cells') {
                var mergeRange = resolved.selected, mb = mergeRange.Zh.Gb, mergeStates = rangeStates(target, mergeRange);
                if (mb.ya === mb.Wa && mb.za === mb.Za) fail('INVALID_RANGE');
                if (model.vC.get(mb).all.length) fail('MERGE_OVERLAP');
                mergeRange.Merge(false);
                if (!model.vC.get(mb).all.some(function (item) { return item.Gb.isEqual(mb); })) fail('STRUCTURE_NOT_APPLIED');
                summaries = cellPatches(target, mergeRange, mergeStates);
                summarize({ range: addressOf(mb) });
                receipt.range = addressOf(mb);
            } else if (op.op === 'unmerge_cells') {
                var unmerge = range(target, op.range, false), ub = unmerge.Zh.Gb;
                if (!model.vC.get(ub).all.some(function (item) { return item.Gb.isEqual(ub); })) fail('NOT_MERGED');
                unmerge.UnMerge();
                if (model.vC.get(ub).all.length) fail('STRUCTURE_NOT_APPLIED');
                summarize({ range: addressOf(ub) });
                receipt.range = addressOf(ub);
            } else if (conditionalOperations.includes(op.op)) {
                receipt = applyConditionalFormat(target, op, summarize);
            } else if (chartOperations.includes(op.op)) {
                receipt = chartApply(op, target, summarize);
            }
            return { summaries: summaries, receipt: receipt, observed: observed || { target: target, selected: resolved.selected } };
        }
        function describeStructure(patch) {
            if (nativeObjectOp(patch.action)) {
                var object = patch.objectAfter || patch.objectBefore;
                function describe(value) { return value ? value.name + ' · ' + value.range : '无'; }
                return {sheet:patch.sheet,address:object.range,label:tableOps.includes(patch.action) ? 'Excel 表格' : '数据透视表',before:describe(patch.objectBefore),after:describe(patch.objectAfter)};
            }
            if (protectionOps.includes(patch.action)) {
                var book = patch.action === 'set_workbook_protection', key = book ? 'o8a' : 'sheet';
                return { sheet:patch.sheet, address:'A1', label:book ? '工作簿结构保护' : '工作表保护',
                    before:patch.protectionBefore?.[key] ? '已开启' : '已关闭', after:patch.protectionAfter?.[key] ? '已开启' : '已关闭' };
            }
            if (drawingOps.includes(patch.action)) {
                var before = patch.drawingBefore, after = patch.drawingAfter, drawing = after || before;
                function describe(item) { return item ? [item.anchor, item.width + ' × ' + item.height + ' 毫米', item.text].filter(Boolean).join('，') : '无'; }
                return { sheet:patch.sheet, address:drawing.anchor || 'A1', label:drawing.kind === 'image' ? '工作表图片' : '工作表形状',
                    before:describe(before), after:describe(after) };
            }
            if (rangeEditOps.includes(patch.action)) {
                var names = {insert_cells:'插入单元格', delete_cells:'删除单元格', copy_range:'复制区域', cut_range:'剪切区域', fill_series:'填充序列'};
                return { sheet:patch.destinationSheet, address:patch.destinationRange, label:names[patch.action],
                    before:patch.sheet + ' ' + patch.range, after:patch.destinationSheet + ' ' + patch.destinationRange };
            }
            if (patch.action === 'set_cell_hyperlink') return describeCellHyperlink(patch);
            if (dataValidationOperation(patch.action)) return describeDataValidation(patch);
            if (noteOps.includes(patch.action)) return { sheet:patch.sheet, address:patch.cell,
                label:({ add_cell_note:'添加批注', edit_cell_note:'编辑批注', delete_cell_note:'删除批注' })[patch.action],
                before:patch.noteBefore ? clip(patch.noteBefore.Text, 160) : '', after:patch.noteAfter ? clip(patch.noteAfter.Text, 160) : '' };
            var label, before = '', after = '', address = 'A1', sheetName = patch.action === 'rename_sheet' ? patch.to : patch.sheet;
            if (patch.action === 'insert_rows') {
                label = '在第 ' + patch.row + ' 行前插入 ' + patch.count + ' 行'; before = '原第 ' + patch.row + ' 行及以下内容'; after = '已插入 ' + patch.count + ' 个空行，后续行下移';
                address = a1(patch.row - 1, 0) + ':' + a1(patch.row + patch.count - 2, 16383);
            } else if (patch.action === 'insert_columns' || patch.action === 'delete_columns') {
                var letters = columnLetters(patch.column - 1) + (patch.count > 1 ? '–' + columnLetters(patch.column + patch.count - 2) : '');
                label = patch.action === 'insert_columns' ? '在 ' + columnLetters(patch.column - 1) + ' 列前插入 ' + patch.count + ' 列' : '删除 ' + letters + ' 列';
                before = patch.action === 'insert_columns' ? '原 ' + columnLetters(patch.column - 1) + ' 列及右侧内容' : Object.keys(patch.cells).slice(0, 4).map(function (key) { return key + ' ' + clip(describeCell(patch.cells[key]), 40); }).join('；') || '（无内容）';
                after = patch.action === 'insert_columns' ? '已插入 ' + patch.count + ' 个空列，右侧列后移' : '已删除，右侧列左移并原生更新公式';
                address = a1(0, patch.column - 1) + ':' + a1(1048575, patch.column + patch.count - 2);
            } else if (patch.action === 'add_sheet') { label = '新建工作表'; before = '（不存在）'; after = '工作表「' + patch.sheet + '」'; }
            else if (patch.action === 'rename_sheet') { label = '重命名工作表'; before = '「' + patch.from + '」'; after = '「' + patch.to + '」'; }
            else if (patch.action === 'delete_sheet') { label = '删除工作表'; before = '第 ' + (patch.index + 1) + ' 张表'; after = '已删除' + (patch.formulaCount ? '，影响 ' + patch.formulaCount + ' 个公式' : ''); }
            else if (patch.action === 'move_sheet') { label = '移动工作表'; before = '第 ' + (patch.index + 1) + ' 张表'; after = '第 ' + (patch.toIndex + 1) + ' 张表'; }
            else if (patch.action === 'copy_sheet') { label = '复制工作表'; before = '源表「' + patch.from + '」'; after = '第 ' + (patch.index + 1) + ' 张表「' + patch.sheet + '」'; }
            else if (patch.action === 'set_sheet_properties') {
                label = '工作表属性';
                function propertiesText(state) { return (state.hidden === 'veryHidden' ? '深度隐藏' : state.hidden ? '隐藏' : '可见') + '，标签' + (state.tabColor || '默认颜色'); }
                before = propertiesText(patch.before); after = propertiesText(patch.after);
            }
            else if (patch.action === 'freeze_panes') {
                var text = function (s) { return s.rows || s.columns ? '冻结前 ' + s.rows + ' 行、前 ' + s.columns + ' 列' : '未冻结'; };
                label = '冻结窗格'; before = text(patch.before); after = text(patch.after);
            } else if (patch.action === 'set_autofilter') { label = '添加筛选'; before = '无筛选'; after = '筛选范围 ' + patch.range; address = patch.range; }
            else if (['set_filter_criteria', 'clear_filter_criteria'].includes(patch.action)) {
                label = '筛选条件'; address = patch.after.range;
                function filterText(state) {
                    return Object.keys(state.criteria).map(function (column) {
                        var rule = state.criteria[column];
                        return column + ' 列：' + (rule.values ? rule.values.join('、') : rule.contains !== undefined ? '包含 ' + rule.contains
                            : rule.topN !== undefined ? '前 ' + rule.topN + ' 项' : rule.native ? '其他原生条件' : rule.comparison + ' ' + rule.number);
                    }).join('，') || '无条件';
                }
                before = filterText(patch.before); after = filterText(patch.after);
            } else if (patch.action === 'set_print_settings') {
                label = '打印设置';
                function printText(state) {
                    return [state.orientation === 'landscape' ? '横向' : '纵向', state.paperSize,
                        state.fit ? '宽 ' + (state.fit.wide || '不限') + ' 页，高 ' + (state.fit.tall || '不限') + ' 页' : state.scalePercent + '%',
                        state.printArea && '区域 ' + state.printArea, state.repeatRows && '重复行 ' + state.repeatRows,
                        state.repeatColumns && '重复列 ' + state.repeatColumns, state.header && '页眉 ' + state.header, state.footer && '页脚 ' + state.footer].filter(Boolean).join('，');
                }
                before = printText(patch.before); after = printText(patch.after);
            } else if (patch.action === 'remove_autofilter') { label = '取消筛选'; before = '筛选范围 ' + patch.range; after = '无筛选'; address = patch.range; }
            else if (patch.action === 'sort_range') { label = '排序'; address = patch.range; after = patch.movedRows + ' 行调序'; }
            else if (patch.action === 'merge_cells') { label = '合并单元格'; before = '未合并'; after = '已合并 ' + patch.range + '（仅保留左上角内容）'; address = patch.range; }
            else if (patch.action === 'unmerge_cells') { label = '取消合并'; before = '已合并 ' + patch.range; after = '未合并'; address = patch.range; }
            else if (conditionalOperations.includes(patch.action)) {
                function ruleText(state) {
                    if (!state) return '无此规则';
                    var rule = state.descriptor, criteria = rule.rule;
                    var comparison = { lessThan:'小于', lessThanOrEqual:'小于等于', greaterThan:'大于', greaterThanOrEqual:'大于等于',
                        equal:'等于', notEqual:'不等于', between:'介于', notBetween:'不介于', containsText:'包含文本' }[criteria.operator || criteria.type];
                    return [rule.ranges.join(', '), comparison, criteria.text || criteria.formula1 || rule.details.formula1, criteria.formula2,
                        rule.format?.fill ? '填充 ' + rule.format.fill : null, rule.format?.color ? '字体 ' + rule.format.color : null,
                        rule.format?.bold == null ? null : rule.format.bold ? '加粗' : '常规字重'].filter(Boolean).join('，');
                }
                label = ({ add_conditional_format:'添加', set_conditional_format:'修改', delete_conditional_format:'删除' }[patch.action]) + '条件格式';
                before = ruleText(patch.cfBefore); after = ruleText(patch.cfAfter);
                address = (patch.cfAfter || patch.cfBefore).descriptor.ranges[0];
            } else if (chartOperations.includes(patch.action)) {
                return describeChart(patch);
            }
            return { sheet: sheetName, address: address, label: label, before: before, after: after };
        }
        // Resolve and check every target under the same collaboration lock, before any write.
        function matchesExpected(op, resolved, changes) {
            var target = resolved.target, model = target.Hb, selected = resolved.selected;
            function matches(value) { return value === op.expected; }
            if (op.op === 'replace_matches') return matches(findWorkbook(op.find).result.expected);
            if (op.op === 'delete_rows') return rowReadMatches(target, op);
            if (dimensionOperation(op)) return matches(dimensionSignature(dimensionSnapshot(target, resolved.axis, resolved.index)));
            if (op.op === 'set_outline') return matches(outlineRead(target).expected);
            if (nameOperation(op.op)) return matches(namesExpected(definedNames()));
            if (rangeEditOps.includes(op.op)) return rangeEditMatches(op, resolved);
            if (dataValidationOperation(op.op)) return matches(validationExpected(target, validationRules(target).map(validationDescribe)));
            if (protectionOps.includes(op.op)) return matches(protectionRead(target, op.op === 'set_workbook_protection').expected);
            if (op.op === 'add_sheet' || op.op === 'move_sheet') return matches(workbookExpected());
            if (['delete_sheet','copy_sheet','set_sheet_properties'].includes(op.op)) {
                var entry = sheetEntry(target);
                return matches(op.op === 'set_sheet_properties' ? entry.propertiesExpected : entry.expected);
            }
            if (op.op === 'set_print_settings') return matches(sheetStateExpected(target, 'print', printSettings(target)));
            if (op.op.endsWith('_filter_criteria')) {
                var table = op.tableName && model.Al.JHb(op.tableName);
                return (!op.tableName || table) && matches(filterExpected(target, table, filterState(target, table)));
            }
            if (op.drawingId) {
                var drawing = sheetDrawings(target).find(function (item) { return String(item.Mc.Ib()) === op.drawingId; });
                return drawing && matches(drawingRead(target, drawing).expected);
            }
            if (drawingOps.includes(op.op)) return matches(sheetStateExpected(target, 'drawings', sheetDrawings(target).map(function (item) {
                return drawingRead(target, item);
            })));
            if (op.tableName && tableOps.includes(op.op) && op.op !== 'create_excel_table') {
                var nativeTable = model.Al.JHb(op.tableName);
                return nativeTable && matches(objectEntry(target, tableFacts(nativeTable)).expected);
            }
            if (op.pivotName) {
                var pivot = model.Xo.find(function (item) { return item.name === op.pivotName; });
                return pivot && matches(objectEntry(target, pivotFacts(pivot)).expected);
            }
            if (op.chartId) {
                var chart = chartDrawings(model).find(function (item) { return String(item.Mc.Ib()) === op.chartId; });
                return chart && chartRead(model, chart).chartExpected === op.chartExpected;
            }
            if (op.ruleId) {
                var rule = model.TF.find(function (item) { return String(item.id) === op.ruleId; });
                return rule && matches(ruleEntry(target, rule).expected);
            }
            if (noteOps.includes(op.op) && op.op !== 'add_cell_note') {
                var note = nativeNote(target, selected.Zh.Gb);
                return note && matches(noteExpected(target, op.cell, noteState(note)));
            }
            if (op.cell) return matches(cellExpected(snapshot(target, selected)));
            if (['clear_range','set_range_values','set_range_format','merge_cells','sort_range'].includes(op.op))
                return rangeMatches(target, selected, rangeStates(target, selected), op.expected, op.op === 'sort_range', changes);
            return matches(structureExpected(target));
        }
        // ---- AI round undo (spreadsheet-undo-v1) ----
        // Entries keep the op sequence they were captured in; replaying the flattened
        // timeline newest-first (Java already reverses the batch array) makes every
        // anchor exact at its own undo moment: addresses shifted by later structural
        // ops are still at their recorded positions when that op's turn comes.
        function compactUndoCellState(state) {
            var copy = Object.assign({}, state);
            delete copy.effective; // derived; cellExpected ignores it and it doubles the payload
            return copy;
        }
        var undoBlockerLabels = {
            delete_columns: '删除的列', sort_range: '排序', set_autofilter: '自动筛选', remove_autofilter: '自动筛选',
            set_filter_criteria: '筛选条件', clear_filter_criteria: '筛选条件', set_print_settings: '打印设置',
            add_conditional_format: '条件格式', set_conditional_format: '条件格式', delete_conditional_format: '条件格式',
            insert_chart: '图表', set_chart: '图表', delete_chart: '图表',
            insert_sheet_image: '图片', insert_sheet_text_box: '文本框', insert_sheet_shape: '形状',
            set_sheet_drawing: '绘图对象', delete_sheet_drawing: '绘图对象',
            set_sheet_protection: '工作表保护', set_workbook_protection: '工作簿保护',
            create_excel_table: '表格', set_excel_table: '表格', convert_excel_table: '表格',
            create_pivot_table: '透视表', set_pivot_fields: '透视表', refresh_pivot_table: '透视表', delete_pivot_table: '透视表',
            set_data_validation: '数据验证', remove_data_validation: '数据验证',
            add_cell_note: '批注', edit_cell_note: '批注', delete_cell_note: '批注'
        };
        function sheetUndoCapture(target) {
            try {
                var cells = {}, count = 0;
                visitRangeCells(target.Hb, wholeSheet(), function (raw) {
                    var state = snapshot(target, target.GetRangeByNumber(raw.Uc, raw.bd));
                    if (state.content || state.style || state.hyperlink) { cells[state.address] = compactUndoCellState(state); count++; }
                    return count < 4096;
                });
                if (count >= 4096) return null;
                var rows = {};
                target.Hb.EUc(function (raw) {
                    var state = dimensionSnapshot(target, 'row', raw.index);
                    state.style = pack(raw.Rd);
                    var empty = { sheet: state.sheet, axis: 'row', index: raw.index, props: new sdk.rPe(), autoHeight: false };
                    if (state.style || structuralRowSignature(state) !== structuralRowSignature(empty)) rows[raw.index] = state;
                });
                var columns = {};
                target.Hb.JG.forEach(function (raw, index) {
                    if (!raw) return;
                    var state = dimensionSnapshot(target, 'column', index);
                    var empty = { sheet: state.sheet, axis: 'column', index: index, props: new sdk.qPe(), autoHeight: false };
                    if (dimensionSignature(state) !== dimensionSignature(empty)) columns[index] = state;
                });
                return { name: target.GetName(), properties: sheetProperties(target), tab: pack(target.Hb.kv ? target.Hb.kv.fea : null),
                    cells: cells, rows: rows, columns: columns };
            } catch (error) { return null; }
        }
        function buildSpreadsheetUndo(changes) {
            var undo = { kind: 'spreadsheet-undo-v1', restores: [], inverses: [], blockers: [] }, seq = 0;
            var seenBlockers = new Set();
            function blocker(label) { if (!seenBlockers.has(label)) { seenBlockers.add(label); undo.blockers.push({ label: label }); } }
            function cell(entry) {
                undo.restores.push(Object.assign({ seq: seq++, type: 'cell', sheetId: entry.sheet.id,
                    locationKey: 'c:' + entry.sheet.id + ':' + entry.address,
                    label: '工作表「' + entry.sheet.name + '」' + entry.address }, entry));
            }
            changes.forEach(function (change) {
                if (change.kind === 'spreadsheet-cell-v1')
                    cell({ sheet: change.before.sheet, address: change.before.address, before: compactUndoCellState(change.before), after: compactUndoCellState(change.after) });
                else if (change.kind === 'spreadsheet-dimension-v1')
                    undo.restores.push({ seq: seq++, type: 'dimension', sheet: change.before.sheet, sheetId: change.before.sheet.id,
                        axis: change.before.axis, index: change.before.index, before: change.before, after: change.after,
                        locationKey: 'd:' + change.before.sheet.id + ':' + change.before.axis + ':' + change.before.index,
                        label: '工作表「' + change.before.sheet.name + '」' + (change.before.axis === 'row' ? '第 ' + (change.before.index + 1) + ' 行' : columnLetters(change.before.index) + ' 列') });
                else if (change.kind === 'spreadsheet-delete-rows-v1')
                    undo.inverses.push({ seq: seq++, type: 'reinsert_rows', sheetId: change.sheetId, name: change.sheet,
                        row: change.row, count: change.count, before: change.before, formulaChanges: change.formulaChanges || [],
                        label: '工作表「' + change.sheet + '」第 ' + change.row + '–' + (change.row + change.count - 1) + ' 行' });
                else if (change.kind === 'spreadsheet-name-v1')
                    blocker('定义名称「' + ((change.after || change.before) || {}).name + '」');
                else if (change.kind === 'spreadsheet-structure-v1') {
                    var action = change.action;
                    if (action === 'insert_rows')
                        undo.inverses.push({ seq: seq++, type: 'delete_rows', sheetId: change.sheetId, name: change.sheet, row: change.row, count: change.count,
                            label: '工作表「' + change.sheet + '」第 ' + change.row + '–' + (change.row + change.count - 1) + ' 行' });
                    else if (action === 'insert_columns')
                        undo.inverses.push({ seq: seq++, type: 'delete_columns', sheetId: change.sheetId, name: change.sheet, column: change.column, count: change.count,
                            label: '工作表「' + change.sheet + '」' + change.column + '–' + (change.column + change.count - 1) + ' 列' });
                    else if (action === 'add_sheet' || action === 'copy_sheet')
                        undo.inverses.push({ seq: seq++, type: 'delete_sheet', sheetId: change.sheetId, name: change.sheet,
                            label: (action === 'add_sheet' ? '新增工作表' : '复制的工作表') + '「' + change.sheet + '」' });
                    else if (action === 'rename_sheet')
                        undo.restores.push({ seq: seq++, type: 'rename', sheetId: change.sheetId, beforeName: change.from, afterName: change.to,
                            locationKey: 'n:' + change.sheetId, label: '工作表改名「' + change.from + '」→「' + change.to + '」' });
                    else if (action === 'delete_sheet') {
                        if (change.removed) undo.inverses.push({ seq: seq++, type: 'reinsert_sheet', index: change.index, capture: change.removed,
                            label: '删除的工作表「' + change.removed.name + '」' });
                        else blocker('删除的工作表「' + change.sheet + '」（内容较多，未记录完整撤销数据）');
                    }
                    else if (action === 'move_sheet')
                        undo.inverses.push({ seq: seq++, type: 'move_sheet', sheetId: change.sheetId, backTo: change.index, label: '工作表位置「' + change.sheet + '」' });
                    else if (action === 'set_sheet_properties')
                        undo.restores.push({ seq: seq++, type: 'sheet_properties', sheetId: change.sheetId, name: change.sheet,
                            before: change.before, after: change.after, tabBefore: change.tabBefore, tabChanged: change.tabChanged,
                            locationKey: 'p:' + change.sheetId, label: '工作表属性「' + change.sheet + '」' });
                    else if (action === 'freeze_panes')
                        undo.restores.push({ seq: seq++, type: 'freeze', sheetId: change.sheetId, name: change.sheet,
                            before: change.before, after: change.after, locationKey: 'f:' + change.sheetId, label: '冻结窗格「' + change.sheet + '」' });
                    else if (action === 'merge_cells')
                        undo.inverses.push({ seq: seq++, type: 'unmerge', sheetId: change.sheetId, name: change.sheet, range: change.range,
                            label: '工作表「' + change.sheet + '」合并单元格 ' + change.range });
                    else if (action === 'unmerge_cells')
                        undo.inverses.push({ seq: seq++, type: 'merge', sheetId: change.sheetId, name: change.sheet, range: change.range,
                            label: '工作表「' + change.sheet + '」取消合并 ' + change.range });
                    else if (action === 'set_cell_hyperlink')
                        cell({ sheet: change.before.sheet, address: change.cell, before: compactUndoCellState(change.before), after: compactUndoCellState(change.after) });
                    else if (['insert_cells', 'delete_cells', 'copy_range', 'cut_range', 'fill_series'].includes(action)) return; // per-cell patches cover these
                    else blocker(undoBlockerLabels[action] || '结构修改（' + action + '）');
                }
            });
            return undo;
        }
        function undoResolveSheet(sheetId, name) {
            // Runtime sheet ids regenerate when the editor reopens; names survive. Prefer an id
            // match, then a unique name match, so cross-editor undo still anchors correctly.
            var sheets = Api.GetSheets();
            var byId = sheetId !== undefined && sheetId !== null
                ? sheets.find(function (item) { return String(item.Hb.Cd()) === String(sheetId); }) : null;
            if (byId && (name === undefined || byId.GetName() === name)) return byId;
            if (name !== undefined) {
                var byName = sheets.filter(function (item) { return item.GetName() === name; });
                if (byName.length === 1) return byName[0];
            }
            if (byId) return byId;
            fail('SHEET_NOT_FOUND');
        }
        function undoRestoreConflict(entry) {
            try {
                if (entry.type === 'cell') {
                    var target = undoResolveSheet(entry.sheetId, entry.sheet && entry.sheet.name);
                    // Merge state is owned by the merge/unmerge inverses, not by cell restores.
                    return canonicalCellSignature(snapshot(target, range(target, entry.address, true))) === canonicalCellSignature(entry.after)
                        ? null : '该处在 AI 修改后又被编辑或无法再定位';
                }
                if (entry.type === 'dimension') {
                    var dim = undoResolveSheet(entry.sheetId, entry.sheet && entry.sheet.name);
                    return dimensionSignature(dimensionSnapshot(dim, entry.axis, entry.index)) === dimensionSignature(entry.after)
                        ? null : '该处在 AI 修改后又被编辑或无法再定位';
                }
                if (entry.type === 'rename')
                    return undoResolveSheet(entry.sheetId, entry.afterName).GetName() === entry.afterName ? null : '该处在 AI 修改后又被编辑或无法再定位';
                if (entry.type === 'sheet_properties') {
                    var owner = undoResolveSheet(entry.sheetId, entry.name);
                    return JSON.stringify(sheetProperties(owner)) === JSON.stringify(entry.after)
                        ? null : '该处在 AI 修改后又被编辑或无法再定位';
                }
                if (entry.type === 'freeze') {
                    var pane = undoResolveSheet(entry.sheetId, entry.name);
                    return JSON.stringify(sheetFreeze(pane)) === JSON.stringify(entry.after) ? null : '该处在 AI 修改后又被编辑或无法再定位';
                }
            } catch (error) { return '无法再定位该位置'; }
            return null;
        }
        function flattenSpreadsheetUndo(batches) {
            var units = [];
            batches.forEach(function (batch) {
                if (!batch || typeof batch !== 'object') return;
                var entries = [];
                (batch.restores || []).forEach(function (entry) { entries.push({ entry: entry, kind: 'restore' }); });
                (batch.inverses || []).forEach(function (entry) { entries.push({ entry: entry, kind: 'inverse' }); });
                entries.sort(function (a, b) { return (b.entry.seq || 0) - (a.entry.seq || 0); });
                units.push(entries);
            });
            return units; // batch order is already newest-first from the Java service
        }
        function undoSpreadsheetPrepare(batches, force) {
            var units = flattenSpreadsheetUndo(batches), conflicts = [], latest = new Set(), blockers = [];
            batches.forEach(function (batch) {
                (batch && batch.blockers || []).forEach(function (item) { if (item && item.label) blockers.push({ label: item.label }); });
            });
            units.forEach(function (entries) {
                entries.forEach(function (unit) {
                    if (unit.kind !== 'restore' || !unit.entry.locationKey || latest.has(unit.entry.locationKey)) return;
                    latest.add(unit.entry.locationKey);
                    var reason = undoRestoreConflict(unit.entry);
                    if (reason) conflicts.push({ label: unit.entry.label, reason: reason, key: unit.entry.locationKey });
                });
            });
            if (conflicts.length && !force)
                fail('UNDO_CONFLICT\n以下位置在 AI 修改后又被编辑，未做任何撤销：'
                    + conflicts.map(function (item) { return item.label; }).join('；'));
            return { units: units, conflicts: conflicts, blockers: blockers };
        }
        function applySpreadsheetRestore(entry) {
            if (entry.type === 'cell') {
                var target = undoResolveSheet(entry.sheetId, entry.sheet && entry.sheet.name);
                var cell = range(target, entry.address, true);
                var reason = undoRestoreConflict(entry);
                if (reason) fail('CHANGED');
                restoreCellHyperlink(cell, entry.before, entry.after);
            } else if (entry.type === 'dimension') {
                var dim = undoResolveSheet(entry.sheetId, entry.sheet && entry.sheet.name);
                if (dimensionSignature(dimensionSnapshot(dim, entry.axis, entry.index)) !== dimensionSignature(entry.after)) fail('CHANGED');
                restoreDimension(dim, entry.before);
            } else if (entry.type === 'rename') {
                var owner = undoResolveSheet(entry.sheetId, entry.afterName);
                if (owner.GetName() !== entry.afterName) fail('CHANGED');
                owner.SetName(entry.beforeName);
                if (owner.GetName() !== entry.beforeName) fail('STRUCTURE_NOT_APPLIED');
            } else if (entry.type === 'sheet_properties') {
                var sheetTarget = undoResolveSheet(entry.sheetId, entry.name);
                if (JSON.stringify(sheetProperties(sheetTarget)) !== JSON.stringify(entry.after)) fail('CHANGED');
                setSheetProperties(sheetTarget, entry.before.hidden, entry.tabChanged === true ? entry.tabBefore : undefined);
            } else if (entry.type === 'freeze') {
                var pane = undoResolveSheet(entry.sheetId, entry.name);
                if (JSON.stringify(sheetFreeze(pane)) !== JSON.stringify(entry.after)) fail('CHANGED');
                var view = Api.zc.Qf(pane.GetIndex());
                view.jud(entry.before.columns, entry.before.rows);
            } else fail('UNSUPPORTED_ACTION');
        }
        function blankUndoAfter(state) {
            return { sheet: state.sheet, address: state.address, content: null, style: null, hyperlink: null, mergedRange: null };
        }
        function applySpreadsheetInverse(entry) {
            var target = undoResolveSheet(entry.sheetId, entry.name);
            if (entry.type === 'delete_rows' || entry.type === 'delete_columns') {
                var rows = entry.type === 'delete_rows';
                var first = rows ? entry.row : entry.column, last = first + entry.count - 1;
                showSheet(target);
                if (rows) target.GetRows(first + ':' + last).Select();
                else target.GetCols(columnLetters(first - 1) + ':' + columnLetters(last - 1)).Select();
                nativeStep(function () { Api.asc_deleteCells(window.Asc.c_oAscDeleteOptions[rows ? 'DeleteRows' : 'DeleteColumns']); });
            } else if (entry.type === 'reinsert_rows') {
                showSheet(target);
                target.GetRows(entry.row + ':' + (entry.row + entry.count - 1)).Select();
                nativeStep(function () { Api.asc_insertCells(window.Asc.c_oAscInsertOptions.InsertRows); });
                Object.keys(entry.before.cells || {}).forEach(function (address) {
                    var state = entry.before.cells[address];
                    restoreCellHyperlink(range(target, address, true), state, blankUndoAfter(state));
                });
                Object.keys(entry.before.rows || {}).forEach(function (index) { restoreDimension(target, entry.before.rows[index]); });
                (entry.formulaChanges || []).forEach(function (change) {
                    try {
                        var owner = undoResolveSheet(change.sheet && change.sheet.id, change.sheet && change.sheet.name);
                        var cell = range(owner, change.address, true);
                        if (cell.Zh.$K() && cell.Zh.Ps() === change.after) cell.Zh.Fca(new sdk.IVa(change.before, new sdk.ora()));
                    } catch (error) { /* formula rebasing is best-effort */ }
                });
            } else if (entry.type === 'delete_sheet') {
                if (!visibleAfterRemoving(target)) fail('CHANGED');
                deleteSheet(target);
            } else if (entry.type === 'reinsert_sheet') {
                var capture = entry.capture;
                Api.asc_showWorksheet(Api.GetSheets().length - 1);
                nativeStep(function () { Api.asc_addWorksheet(capture.name); });
                var added = Api.GetSheet(capture.name);
                if (!added) fail('STRUCTURE_NOT_APPLIED');
                if (entry.index !== undefined && added.GetIndex() !== entry.index) moveSheet(added, entry.index);
                setSheetProperties(added, capture.properties.hidden, capture.tab);
                Object.keys(capture.cells || {}).forEach(function (address) {
                    restoreCellHyperlink(range(added, address, true), capture.cells[address], blankUndoAfter(capture.cells[address]));
                });
                Object.keys(capture.rows || {}).forEach(function (index) { restoreDimension(added, capture.rows[index]); });
                Object.keys(capture.columns || {}).forEach(function (index) { restoreDimension(added, capture.columns[index]); });
            } else if (entry.type === 'move_sheet') {
                moveSheet(target, entry.backTo);
            } else if (entry.type === 'unmerge') {
                var merge = range(target, entry.range, false);
                merge.UnMerge();
            } else if (entry.type === 'merge') {
                var unmerge = range(target, entry.range, false);
                unmerge.Merge(false);
            } else fail('UNSUPPORTED_ACTION');
        }
        function applySpreadsheetUndo(prepared) {
            var restored = 0, skipped = [];
            var conflictReasons = new Map(prepared.conflicts.map(function (item) { return [item.key, item.reason]; }));
            prepared.units.forEach(function (entries) {
                entries.forEach(function (unit) {
                    if (unit.kind === 'restore' && unit.entry.locationKey && conflictReasons.has(unit.entry.locationKey)) {
                        skipped.push({ label: unit.entry.label, reason: conflictReasons.get(unit.entry.locationKey) });
                        return;
                    }
                    try {
                        if (unit.kind === 'restore') applySpreadsheetRestore(unit.entry);
                        else applySpreadsheetInverse(unit.entry);
                        restored++;
                    } catch (error) {
                        var code = String(error.message || error);
                        skipped.push({ label: unit.entry.label || unit.entry.type || '位置',
                            reason: code === 'CHANGED' ? '该处在 AI 修改后又被编辑或无法再定位' : '恢复失败：' + code });
                    }
                });
            });
            return { restored: restored, skipped: skipped, blockers: prepared.blockers };
        }
        if (request.action === 'selection') response.result = readSelection();
        else if (request.action === 'locate') response.result = locate(request.anchor);
        else if (request.action === 'image_sources') {
            var sources = new Set();
            Api.GetSheets().forEach(function (target) {
                sheetDrawings(target).filter(isImageDrawing).forEach(function (drawing) { sources.add(drawing.Mc.zo.qj); });
            });
            response.result = { images:Array.from(sources, function (source) {
                return { source:source, url:AscCommon.dH.Ryc(source) || AscCommon.dH.B2(source) || source };
            }) };
        } else if (request.action === 'prepare_xlsx_images') {
            AscCommon.gda(Api, request.images, function (uploaded) {
                Promise.all(request.images.map(function (source, index) {
                    if (!uploaded || !uploaded[index] || !uploaded[index].url) return null;
                    return new Promise(function (resolve) {
                        var image = new window.Image();
                        image.onload = function () { resolve([source, { url:uploaded[index].url, width:image.naturalWidth, height:image.naturalHeight }]); };
                        image.onerror = function () { resolve(null); };
                        image.src = source;
                    });
                })).then(function (images) { response.result = Object.fromEntries(images.filter(Boolean)); send(); });
            }, false);
            return;
        }
        else if (request.action === 'view') {
            var target = sheet(request.sheet, request.sheetId);
            if (request.page !== undefined) fail('UNSUPPORTED_PAGE_SELECTOR');
            if (target.Hb.FD()) fail('SHEET_HIDDEN');
            var selected = request.range === undefined ? target.GetSelection() : range(target, request.range, false);
            // SetActive only switches the model. asc_showWorksheet also displays and scrolls it.
            Api.asc_showWorksheet(target.GetIndex());
            selected.Select();
            response.result = { sheet: identity(target), range: selected.GetAddress(false, false, 'xlA1'), selectionOnly: true };
        }
        else if (request.action === 'read') {
            if (request.find) response.result = findWorkbook(request.find).result;
            else {
                var target = sheet(request.sheet, request.sheetId), selected = request.range === undefined ? target.GetUsedRange() : range(target, request.range, false);
                response.result = readDocument(target, selected);
            }
        } else if (request.action === 'undo') {
            if (request.documentType !== undefined && request.documentType !== 'cell') fail('UNSUPPORTED_ACTION');
            if (!Array.isArray(request.batches) || !request.batches.length || request.batches.length > 200) fail('INVALID_ARGUMENTS');
            // Conflicts abort before any mutation or lock request, mirroring the Word undo flow.
            var undoPrepared = undoSpreadsheetPrepare(request.batches, request.force === true);
            // Any structural inverse (row/column/sheet/merge) locks every sheet plus the
            // workbook; reinserted sheets do not exist yet, so lock choice cannot depend
            // on resolving their anchors here.
            var undoStructural = undoPrepared.units.some(function (entries) {
                return entries.some(function (unit) { return unit.kind === 'inverse'; });
            }), undoTargets = [];
            undoPrepared.units.forEach(function (entries) {
                entries.forEach(function (unit) {
                    try {
                        var target = undoResolveSheet(unit.entry.sheetId, unit.entry.name || unit.entry.sheet && unit.entry.sheet.name);
                        if (unit.entry.type === 'cell') undoTargets.push(range(target, unit.entry.address, true));
                        else if (unit.entry.type === 'dimension') undoTargets.push(dimensionRange(target, unit.entry.axis, unit.entry.index));
                        else if (unit.kind === 'restore') undoTargets.push(target.GetRangeByNumber(0, 0));
                    } catch (error) { /* unresolved anchors surface as per-entry skips at apply */ }
                });
            });
            if (!undoTargets.length && !undoStructural) { response.result = applySpreadsheetUndo(undoPrepared); send(); }
            else locked(undoTargets, function () {
                response.result = applySpreadsheetUndo(undoPrepared);
            }, undoStructural, false, null);
            return;
        } else if (request.action === 'exec') {
            if (!Array.isArray(request.ops) || request.ops.length < 1 || request.ops.length > 50) fail('INVALID_OPS');
            // Invalid later operations still yield receipts for preceding valid operations.
            var scope = request.targets === undefined ? null : scopedPlan(request.ops);
            var targets = scope ? scope.edits.map(function (item) { return item.selected; }) : [];
            var structuralBatch = request.ops.some(function (op) { return op && (['delete_rows', 'replace_matches'].includes(op.op) || structureOperation(op) || outlineOrNameOperation(op.op)); }), objectLocks = [];
            function measuresWidth(op) {
                return op.op === 'set_cell_value' && typeof op.value === 'number'
                    || op.op === 'set_range_values' && op.values.some(function (row) { return row.some(function (value) { return typeof value === 'number'; }); })
                    || op.op === 'set_cell_formula' || op.numberFormat !== undefined;
            }
            var widthTargets = new Map(), planningError;
            for (var o = 0; !scope && o < request.ops.length; o++) {
                try {
                    validate(request.ops[o]);
                    var operation = operationTarget(request.ops[o]);
                    targets.push(operation.selected);
                    if (!structuralBatch && measuresWidth(request.ops[o])) {
                        var widthTarget = operation.target, widthBounds = operation.selected.Zh.Gb;
                        for (var column = widthBounds.za; column <= widthBounds.Za; column++) {
                            if (!autoWidthColumn(widthTarget, column)) continue;
                            widthTargets.set(widthTarget.Hb.Cd() + ':' + column, dimensionRange(widthTarget, 'column', column));
                        }
                    }
                    if (request.ops[o].op === 'sort_range') operation.target.Hb.NQ.forEach(function (note) {
                        if (!note.asc_getDocumentFlag() && operation.selected.Zh.Gb.contains(note.bd,note.Uc))
                            objectLocks.push(noteLock(operation.target,{ ya:note.Uc, za:note.bd }));
                    });
                    if (noteOps.includes(request.ops[o].op)) objectLocks.push(noteLock(operation.target, operation.selected.Zh.Gb));
                    if (nameOperation(request.ops[o].op)) {
                        var edit = request.ops[o], scopeId = edit.nameScope === 'sheet' ? operation.target.Hb.Cd() : null;
                        var name = Api.fk.L5a(edit.definedName, scopeId);
                        objectLocks.push(Api.cj.ija(sdk.$ud.Object, null, -1, name ? name.d5b() : null));
                    }
                } catch (error) { planningError = error; break; }
            }
            function executeBatch() {
                var verified = scope ? scopedPlan(request.ops, scope) : null;
                var results = [], changes = [], observed = null;
                var batch = request.ops.slice(0, planningError ? o + 1 : request.ops.length).map(function (op, index) {
                    if (planningError && index === o) return { error:planningError };
                    try {
                        validate(op);
                        var resolved = verified ? verified.edits[index] : operationTarget(op);
                        return { resolved:resolved, accepted:matchesExpected(op, resolved) };
                    } catch (error) { return { error:error }; }
                });
                for (var i = 0; i < request.ops.length; i++) {
                    var op = request.ops[i], attemptedSheetId = null;
                    try {
                        var initial = batch[i];
                        if (initial.error) throw initial.error;
                        var lockedTarget = initial.resolved.target;
                        if (!Api.GetSheets().some(function (owner) { return owner.Hb === lockedTarget.Hb; })) fail('SHEET_NOT_FOUND');
                        var resolved = initial.resolved, target = resolved.target, selected = resolved.selected, bounds = selected.Zh.Gb;
                        attemptedSheetId = identity(target).id;
                        if (!initial.accepted && (!changes.length || !matchesExpected(op, resolved, changes))) fail('CONFLICT');
                        var previousObservation = observed;
                        observed = resolved;
                        if (op.op === 'replace_matches') {
                            var replaced = replaceMatches(op);
                            changes = changes.concat(replaced.summaries);
                            results.push(Object.assign({ index:i, op:op.op, status:'applied' }, replaced.receipt));
                            observed = replaced.observed || previousObservation;
                            continue;
                        }
                        guardProtection(op, resolved);
                        if (outlineOrNameOperation(op.op)) {
                            var receipt = op.op === 'set_outline' ? editOutline(target, op, changes)
                                : editName(target, op, changes);
                            results.push(Object.assign({ index:i, op:op.op, status:'applied', sheetId:attemptedSheetId }, receipt));
                            continue;
                        }
                        if (structureOperation(op)) {
                            var applied = structureApply(op, resolved);
                            changes = changes.concat(applied.summaries);
                            results.push(Object.assign({ index: i, op: op.op, status: 'applied', sheetId: rangeEditOps.includes(op.op) || op.op === 'delete_sheet'
                                ? attemptedSheetId : identity(applied.observed.target).id }, applied.receipt));
                            // The prior range also reports protection. Keep its cells visible in the final receipt.
                            observed = protectionOps.includes(op.op) && previousObservation
                                && (op.op === 'set_workbook_protection' || previousObservation.target.Hb === target.Hb)
                                ? previousObservation : applied.observed;
                            continue;
                        }
                        if (op.op === 'delete_rows') {
                            var first = op.row - 1, last = first + op.count - 1;
                            guardDeletion(target, 'row', first, last);
                            var before = rowBand(target, first, last), finalRow = target.Hb.H3() - 1;
                            var formulas = formulaStates(function (owner, raw) { return owner.Hb === target.Hb && raw.Uc >= first; });
                            showSheet(target); target.GetRows(op.row + ':' + (op.row + op.count - 1)).Select();
                            nativeStep(function () { Api.asc_deleteCells(window.Asc.c_oAscDeleteOptions.DeleteRows); });
                            changes.push({ kind:'spreadsheet-delete-rows-v1', sheet:target.GetName(), sheetId:attemptedSheetId,
                                row:op.row, count:op.count, before:before, finalRow:finalRow, formulaChanges:changedFormulas(formulas) });
                            results.push({ index: i, op: op.op, status: 'applied', sheetId:identity(target).id, ...deletion('rows', op.row + ':' + (op.row + op.count - 1)) });
                            continue;
                        }
                        if (dimensionOperation(op)) {
                            var dimensionBefore = dimensionSnapshot(target, resolved.axis, resolved.index);
                            if (resolved.axis === 'row' && [target.Hb.Wi].concat(target.Hb.Fh.map(function (table) { return table.Wi; })).some(function (filter) {
                                return filter && filter.bda() && filter.ac.ya < resolved.index && resolved.index <= filter.ac.Wa;
                            })) fail('DIMENSION_FILTERED_ROW');
                            try { applyDimension(target, resolved.axis, resolved.index, op); } catch (error) { restoreDimension(target, dimensionBefore); throw error; }
                            var dimensionAfter = dimensionSnapshot(target, resolved.axis, resolved.index);
                            if (dimensionSignature(dimensionBefore) !== dimensionSignature(dimensionAfter)) changes.push({ kind: 'spreadsheet-dimension-v1', before: dimensionBefore, after: dimensionAfter });
                            var receipt = { index: i, op: op.op, status: 'applied', sheetId: identity(target).id, after: readDimension(target, resolved.axis, resolved.index) };
                            receipt[resolved.axis] = resolved.index + 1; results.push(receipt);
                            continue;
                        }
                        var steps = [], before = [];
                        for (var row = bounds.ya; row <= bounds.Wa; row++) for (var col = bounds.za; col <= bounds.Za; col++) {
                            var cell = target.GetRangeByNumber(row, col);
                            steps.push(cell); before.push(snapshot(target, cell));
                        }
                        steps.forEach(function (cell, index) {
                            if (cell.Zh.uCa() || (before[index].content && before[index].content.array)) fail('UNSUPPORTED_CELL');
                        });
                        var patches = [], resized = [], written = 0;
                        try {
                            steps.forEach(function (cell, index) {
                                written = index + 1;
                                var edit = op;
                                if (op.op === 'set_range_values') edit = { op: 'set_cell_value', value: op.values[Math.floor(index / (bounds.Za - bounds.za + 1))][index % (bounds.Za - bounds.za + 1)] };
                                apply(cell, edit);
                            });
                            steps.forEach(function (cell, index) {
                                var after = snapshot(target, cell);
                                if (signature(before[index]) !== signature(after)) patches.push({ kind: 'spreadsheet-cell-v1', before: before[index], after: after });
                            });
                            if (!scope && measuresWidth(op)) fitNumericCells(target, bounds, resized);
                        } catch (error) {
                            rollbackAutoWidths(resized);
                            for (var index = written - 1; index >= 0; index--) restore(steps[index], before[index]);
                            throw error;
                        }
                        changes = changes.concat(patches, resized);
                        results.push({ index: i, op: op.op, status: 'applied', sheetId: identity(target).id, range: selected.GetAddress(false, false, 'xlA1') });
                    } catch (error) {
                        var code = String(error.message || error);
                        var missingSheet = code === 'SHEET_NOT_FOUND';
                        if (missingSheet) code = 'CONFLICT';
                        if (!/^[A-Z][A-Z0-9_]{0,79}$/.test(code)) {
                            console.error('DocSys spreadsheet edit failed', op && op.op, error);
                            code = op && chartOperations.includes(op.op) ? 'CHART_EDIT_FAILED' : 'EDITOR_OPERATION_FAILED';
                        }
                        var failed = { index: i, op: op && op.op, status: 'failed', code: code };
                        if (bandMessages[code]) failed.message = bandMessages[code];
                        if (code === 'CONFLICT') failed.message = '请重读' + (missingSheet ? '工作簿的 sheets，确认目标工作表后再读取 ' : ' ') + conflictExpectedFields[op.op] + '，并使用最新校验值。';
                        if (error.protectionOption) failed.protectionOption = error.protectionOption;
                        if (attemptedSheetId != null) failed.sheetId = attemptedSheetId;
                        results.push(failed);
                        for (var j = i + 1; j < request.ops.length; j++) results.push({ index: j, op: request.ops[j] && request.ops[j].op, status: 'skipped' });
                        break;
                    }
                }
                response.result = { results: results, applied: results.filter(function (item) { return item.status === 'applied'; }).length, complete: results.every(function (item) { return item.status === 'applied'; }), persistence: 'live-session' };
                if (verified && changes.length) verified.anchors.forEach(function (item) {
                    var accepted = window.docsysSpreadsheetScopes || (window.docsysSpreadsheetScopes = new WeakMap());
                    if (!accepted.has(item.target.Hb)) accepted.set(item.target.Hb, new Map());
                    var entries = accepted.get(item.target.Hb);
                    if (!entries.has(item.key) && entries.size >= 256) entries.delete(entries.keys().next().value);
                    entries.set(item.key, anchorProof(item.target, item.ranges));
                });
                Object.assign(response.result, changeReceipts(changes));
                if (observed) response.result.document = receiptDocument(observed.target, observed.selected, observed.axis, observed.index);
                var undoPayload = buildSpreadsheetUndo(changes);
                // No-diff batches stay recordless so the round keeps reporting "no undo records".
                if (undoPayload.restores.length || undoPayload.inverses.length || undoPayload.blockers.length) response.result.undo = undoPayload;
            }
            // With no resolved first target, there is no write to lock and the batch can return its failure immediately.
            if (!targets.length) { executeBatch(); send(); }
            else locked(Array.from(widthTargets.values()).concat(targets), executeBatch, structuralBatch, !!scope, objectLocks);
            return;
        } else fail('UNKNOWN_ACTION');
    } catch (error) { response.error = String(error.message || error); }
    send();
};
