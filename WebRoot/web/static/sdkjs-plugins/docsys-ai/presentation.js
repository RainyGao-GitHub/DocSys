/* Trusted presentation operations for OnlyOffice 7.0.1 build 37. */
window.docsysAI.presentationCommand = function () {
    var response = { type: 'docsys-ai-result', id: Asc.scope.requestId };
    function send() {
        var frames = window.document.querySelectorAll('iframe');
        for (var i = 0; i < frames.length; i++) {
            if (frames[i].src.includes('/sdkjs-plugins/docsys-ai/')) frames[i].contentWindow.postMessage(response, window.location.origin);
        }
    }
    try {
        var request = JSON.parse(decodeURIComponent(Asc.scope.request));
        var presentation = Api.GetPresentation(), native = presentation.$D;
        if (!native.docsysImageRemap) {
            var remapImages = native.aDa;
            // fUc passes identity image mappings even after autosave. The pinned SDK
            // records them as edits to a saved history point and disconnects coediting.
            native.aDa = function (mapping) {
                var changed = {};
                Object.keys(mapping).forEach(function (source) {
                    if (mapping[source] !== source) changed[source] = mapping[source];
                });
                if (Object.keys(changed).length) return remapImages.call(this, changed);
            };
            native.docsysImageRemap = true;
        }
        function fail(code) { throw new Error(code); }
        function canonical(value) {
            if (!value || typeof value !== 'object') return value;
            if (Array.isArray(value)) return value.map(canonical);
            var result = {};
            Object.keys(value).sort().forEach(function (key) { result[key] = canonical(value[key]); });
            return result;
        }
        function equal(a, b) { return JSON.stringify(canonical(a)) === JSON.stringify(canonical(b)); }
        function content(shape) { return shape.Yc && shape.Yc.content ? Api.Epd(shape.Yc.content) : null; }
        var slideJump = 'ppaction://hlinksldjumpslide';
        function linkTarget(value) {
            if (value.startsWith(slideJump)) {
                var index = Number(value.slice(slideJump.length));
                return { targetSlideId:native.Le[index] ? String(native.Le[index].Ya) : null, targetSlide:index };
            }
            return { url:value };
        }
        function paragraphItems(p) {
            return Array.from({ length:p.GetElementsCount() }, function (_, i) {
                var item = p.GetElement(i), kind = item.GetClassType();
                if (kind === 'hyperlink') return { raw:p.Ia.aa[i], link:true };
                if (kind !== 'run') fail('UNSUPPORTED_CONTENT');
                return { raw:item.qf, link:false };
            });
        }
        function inlineRuns(p) {
            return paragraphItems(p).flatMap(function (item) { return item.link ? item.raw.aa : [item.raw]; });
        }
        function paragraphLinks(p) {
            var offset = 0, links = [];
            paragraphItems(p).forEach(function (entry) {
                var item = entry.raw, link = entry.link;
                var label = link ? item.aa.map(runText).join('') : runText(item);
                if (link) links.push(Object.assign({ start:offset, end:offset + label.length, text:label }, linkTarget(item.qa)));
                offset += label.length;
            });
            return links;
        }
        function editTextLink(p, op, destination, range) {
            var offset = 0, chosen = [], existing;
            paragraphItems(p).forEach(function (entry) {
                var item = entry.raw, link = entry.link;
                var words = link ? item.aa.map(runText).join('') : runText(item);
                var start = Math.max(0, range[0] - offset), end = Math.min(words.length, range[1] - offset);
                offset += words.length;
                if (end <= start) return;
                if (link) {
                    if (range[0] !== offset - words.length || range[1] !== offset) fail('HYPERLINK_OVERLAP');
                    existing = item;
                } else chosen.push([item, start, end, words]);
            });
            if ((op.remove || !destination) && !existing) fail('HYPERLINK_NOT_FOUND');
            var raw = p.Ia;
            if (op.remove) {
                var index = raw.aa.indexOf(existing);
                raw.wk(index, 1);
                existing.aa.slice().forEach(function (run, i) { raw.Ce(index + i, run); });
                return null;
            }
            var link = existing || new AscCommonWord.MU();
            if (destination) link.yC(destination);
            if (!existing) {
                var runs = chosen.map(function (entry) {
                    var [run, start, end, words] = entry, index = raw.aa.indexOf(run);
                    if (end < words.length) raw.Ef(index + 1, run.$Oa(Array.from(words.slice(0, end)).length));
                    if (start > 0) { run = run.$Oa(Array.from(words.slice(0, start)).length); raw.Ef(index + 1, run); }
                    return run;
                });
                var index = raw.aa.indexOf(runs[0]);
                raw.wk(index, runs.length);
                runs.forEach(function (run, i) { link.Ce(i, run); });
                raw.Ce(index, link);
            }
            if (op.text !== undefined && op.text !== link.aa.map(runText).join('')) {
                var first = link.aa[0];
                var run = new first.constructor(raw);
                run.Dj(first.fa.La()); run.Uj(op.text);
                link.wk(0, link.aa.length); link.Ce(0, run);
            }
            var label = link.aa.map(runText).join('');
            return Object.assign({ start:range[0], end:range[0] + label.length, text:label }, linkTarget(link.qa));
        }
        function text(p) { return inlineRuns(p).map(runText).join(''); }
        function runText(run) {
            // The pinned reader emits ASCII space for every space node, losing its code point.
            var observed = Object.create(run);
            observed.aa = run.aa.map(function (item) {
                if (item.ea !== AscCommonWord.bof.prototype.ea) return item;
                var character = Object.create(item);
                character.ea = AscCommonWord.cof.prototype.ea;
                return character;
            });
            return observed.tn(true, false, { Ze: false, cya: true, sGf: String.fromCharCode(9) })
                .split(String.fromCharCode(13)).join(String.fromCharCode(10));
        }
        var runFieldTable = {
            font:{direct:function (raw) { return raw.Nb?.Af?.Fa || raw.Nb?.EF?.Fa || raw.hf?.Fa; }},
            fontEastAsia:{direct:function (raw) { return raw.Nb?.Fg?.Fa || raw.Nb?.VD?.Fa; }},
            fontComplexScript:{direct:function (raw) { return raw.Nb?.Og?.Fa || raw.Nb?.UD?.Fa; }},
            bold:{direct:function (raw) { return raw.gd != null; }}, italic:{direct:function (raw) { return raw.Fe != null; }},
            size:{direct:function (raw) { return raw.GNa != null || raw.Pb != null; }}, color:{direct:function (raw) { return raw.hb != null; }},
            underlineStyle:{direct:function (raw) { return raw.Di != null; }},
            strikethrough:{direct:function (raw) { return raw.Gj || raw.Lh != null; }},
            baseline:{direct:function (raw) { return raw.ti != null; }},
            characterSpacing:{direct:function (raw) { return raw.dc != null; }}
        };
        var paragraphFieldTable = {
            lineSpacing:{direct:function (raw) { return raw.dc?.wc != null || raw.dc?.uj != null; }},
            spaceBefore:{direct:function (raw) { return raw.dc?.Bj != null && raw.dc?.b5 == null; }},
            spaceAfter:{direct:function (raw) { return raw.dc?.Ng != null && raw.dc?.Z4 == null; }},
            firstLineIndent:{direct:function (raw) { return raw.Zb?.Qe != null; }}
        };
        var runFields = Object.keys(runFieldTable), paragraphFields = Object.keys(paragraphFieldTable);
        var characterFields = ['underlineStyle', 'strikethrough', 'baseline', 'characterSpacing'];
        function format(raw) {
            var color = raw.hb ? raw.hgf() : raw.va;
            var source = raw.hb && raw.hb.fill && raw.hb.fill.color, modifiers = source && source.Be && source.Be.Be;
            var colorSource = null;
            if (source && source.color && source.color.RGBA && (modifiers && modifiers.length || raw.hb.Sj != null)) {
                var base = source.color.RGBA;
                colorSource = { base: '#' + [base.R, base.G, base.B].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join(''),
                    modifiers: (modifiers || []).map(function (m) { return { name:m.name, value:m.val }; }) };
                if (raw.hb.Sj != null && !colorSource.modifiers.some(function (m) { return m.name === 'alpha'; }))
                    colorSource.modifiers.push({ name:'alpha', value:Math.round(raw.hb.Sj / 255 * 100000) });
            }
            return { bold: raw.gd == null ? null : raw.gd, italic: raw.Fe == null ? null : raw.Fe,
                font: raw.Nb?.Af?.Fa || raw.hf?.Fa || null, size: raw.GNa ?? raw.Pb ?? null,
                fontEastAsia: raw.Nb?.Fg?.Fa || null, fontComplexScript: raw.Nb?.Og?.Fa || null,
                colorSource: colorSource,
                color: color && !color.gf && [color.r, color.rb, color.b].every(Number.isFinite)
                    ? '#' + [color.r, color.rb, color.b].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('') : null };
        }
        var fontSlots = { font:['Af','EF'], fontEastAsia:['Fg','VD'], fontComplexScript:['Og','UD'] };
        function runFonts(run, paragraph) {
            var inherited = paragraph.ym(false).ib, direct = run.fa;
            var scheme = paragraph.Ni()?.eg.bn, values = {}, sources = {};
            Object.entries(fontSlots).forEach(function ([key, [slot, reference]]) {
                var authored = direct.Nb?.[reference] || direct.Nb?.[slot]?.Fa || (key === 'font' && direct.hf?.Fa);
                var name = authored || inherited?.Nb[reference] || inherited?.Nb[slot]?.Fa;
                if (name && Object.prototype.hasOwnProperty.call(scheme?.nX || {}, name)) {
                    sources[key] = name;
                    name = scheme.hX(name);
                } else if (!authored) sources[key] = 'style';
                values[key] = name || null;
            });
            if (Object.keys(sources).length) values.fontSource = sources;
            return values;
        }
        var ptPerMm = 72 / 25.4;
        var baselineNames = ['normal', 'superscript', 'subscript'];
        var underlineNames = ['dash', 'dashHeavy', 'dashLong', 'dashLongHeavy', 'double', 'dotDash', 'dotDashHeavy',
            'dotDotDash', 'dotDotDashHeavy', 'dotted', 'dottedHeavy', 'heavy', 'none', 'single', 'wavy', 'wavyDbl', 'wavyHeavy', 'words'];
        function changedFields(requested, current) {
            return Object.fromEntries(Object.entries(requested).filter(function ([key, value]) {
                return value != null && !equal(value, current[key]);
            }));
        }
        function firstParagraph(shape) {
            var doc = content(shape);
            return doc && doc.GetElementsCount() ? doc.GetElement(0) : null;
        }
        function authoredField(shape, scope, key) {
            var paragraph = firstParagraph(shape), run = paragraph && inlineRuns(paragraph)[0];
            if (!paragraph || !run) return false;
            return scope === 'run' ? runFieldTable[key].direct(run.fa) : paragraphFieldTable[key].direct(paragraph.Ia.fa);
        }
        function sourceOrigin(shape, scope, key) {
            shape = shape.sourceShape || shape;
            var slide = native.Le.find(function (item) { return item.rg.Kc.includes(shape); }), info = placeholder(shape);
            if (slide && info) {
                var layoutShape = slide.Rs.rg.Kc.find(function (item) { return equal(placeholder(item), info); });
                if (layoutShape && authoredField(layoutShape, scope, key)) return 'layout';
            }
            return 'master';
        }
        function fieldSources(shape, scope, values, direct, fonts) {
            var table = scope === 'run' ? runFieldTable : paragraphFieldTable, sources = {};
            Object.keys(table).forEach(function (key) {
                if (table[key].direct(direct)) sources[key] = 'explicit';
                else if (scope === 'run' && fontSlots[key] && fonts?.fontSource?.[key]?.startsWith('+')) sources[key] = 'theme';
                else sources[key] = sourceOrigin(shape, scope, key);
            });
            return sources;
        }
        function runFormat(run, paragraph, shape) {
            var effective = run.oh(false), fonts = runFonts(run, paragraph);
            return Object.assign(format(effective), fonts, characterFormat(effective),
                { formatSource:fieldSources(shape, 'run', null, run.fa, fonts) });
        }
        function listKind(bullet) {
            var type = bullet?.Vg?.type;
            return type === AscFormat.ima ? 'numbered' : type === AscFormat.kra || type === AscFormat.v7b ? 'bullet' : 'none';
        }
        function characterFormat(raw) {
            return { underlineStyle:raw.Di == null ? null : raw.Di === true ? 'single' : raw.Di === false ? 'none' : underlineNames[raw.Di],
                strikethrough:raw.Gj ? 'double' : raw.Lh != null ? raw.Lh ? 'single' : 'none' : null,
                baseline:raw.ti == null ? null : baselineNames[raw.ti],
                characterSpacing:raw.dc == null ? null : Math.round(raw.dc * ptPerMm * 100) / 100 };
        }
        function paragraphFormat(raw, direct, shape) {
            var spacing = raw.dc || raw;
            return { lineSpacing:spacing.uj === window.Asc.LB ? { multiple:spacing.wc }
                    : spacing.uj === window.Asc.EM ? { points:Math.round(spacing.wc * ptPerMm * 100) / 100 } : null,
                spaceBefore:spacing.b5 != null || spacing.Bj == null ? null : Math.round(spacing.Bj * ptPerMm * 100) / 100,
                spaceAfter:spacing.Z4 != null || spacing.Ng == null ? null : Math.round(spacing.Ng * ptPerMm * 100) / 100,
                firstLineIndent:raw.Zb.Qe == null ? null : Math.round(raw.Zb.Qe * ptPerMm * 1000) / 1000,
                formatSource:fieldSources(shape, 'paragraph', null, direct) };
        }
        var boxMargins = { left:'Pw', right:'mx', top:'ox', bottom:'Gx' };
        var boxAnchors = ['bottom', 'middle', 'distributed', 'justified', 'top'];
        var boxFit = ['none', 'resize', 'shrink'];
        function textBox(shape) {
            var raw = shape.At();
            var values = { anchor:boxAnchors[raw.anchor], autofit:boxFit[raw.Is ? raw.Is.type : 0], wrap:raw.wrap === AscFormat.NXb };
            Object.keys(boxMargins).forEach(function (key) { values[key] = Math.round(raw[boxMargins[key]] * ptPerMm * 1000) / 1000; });
            return values;
        }
        function applyTextBox(shape, change) {
            change = changedFields(change, textBox(shape));
            if (!Object.keys(change).length) return;
            var raw = shape.Yc.Sm ? shape.Yc.Sm.mb() : new AscFormat.hK();
            Object.keys(boxMargins).forEach(function (key) {
                if (change[key] !== undefined) raw[boxMargins[key]] = change[key] / ptPerMm;
            });
            if (change.anchor !== undefined) raw.anchor = boxAnchors.indexOf(change.anchor);
            if (change.wrap !== undefined) raw.wrap = change.wrap ? AscFormat.NXb : AscFormat.j3a;
            if (change.autofit !== undefined) {
                raw.Is = new AscFormat.W8a(); raw.Is.type = boxFit.indexOf(change.autofit);
            }
            shape.Yc.$o(raw);
        }
        function properties(raw) {
            // Collaboration materializes empty color modifiers without changing the color.
            if (raw.hb || raw.Mb && raw.Mb.hb) {
                raw = Object.assign(Object.create(Object.getPrototypeOf(raw)), raw);
                if (raw.hb) raw.hb = normalizedFill(raw.hb);
                if (raw.Mb && raw.Mb.hb) raw.Mb = Object.assign(Object.create(Object.getPrototypeOf(raw.Mb)), raw.Mb, { hb:normalizedFill(raw.Mb.hb) });
            }
            var memory = new AscCommon.TM(); raw.yc(memory); return memory.pka();
        }
        function normalizedFill(fill) {
            var color = fill && fill.fill && fill.fill.color, modifiers = color && color.Be;
            if (!modifiers || !Array.isArray(modifiers.Be) || modifiers.Be.length) return fill;
            return Object.assign(Object.create(Object.getPrototypeOf(fill)), fill, {
                fill:Object.assign(Object.create(Object.getPrototypeOf(fill.fill)), fill.fill, {
                    color:Object.assign(Object.create(Object.getPrototypeOf(color)), color, { Be:null })
                })
            });
        }
        function decodeProperties(binary, sample, instance) {
            var bytes = AscCommon.EV.decode(binary), raw = instance || new sample.constructor();
            var stream = new AscCommon.RCa(bytes, bytes.length);
            stream.tA = stream.lb;
            // Word property binaries use fixed-point doubles and byte-counted UTF-16 strings.
            stream.Kg = function () { return this.cb() / 100000; };
            stream.lc = function () { return this.rka(this.ld() / 2); };
            raw.xc(stream); return raw;
        }
        function fragment(shape) {
            var writer = new AscCommon.JDb();
            writer.le(0); writer.C2d(shape.Yc); writer.xe(); return writer.pka();
        }
        function persistent(shape) {
            var nv = shape.LHa();
            return { id: nv ? nv.id : null, name: nv ? nv.name : null, type: shape.Yb() };
        }
        function state(shape) {
            var doc = content(shape), paragraphs = [], raw = [];
            for (var i = 0; doc && i < doc.GetElementsCount(); i++) {
                var p = doc.GetElement(i);
                if (p.GetClassType() !== 'paragraph') fail('UNSUPPORTED_CONTENT');
                var runs = [], props = [];
                var items = inlineRuns(p), paragraphText = items.map(runText).join('');
                items.forEach(function (run, index) {
                    if (!runText(run) && (paragraphText || index !== items.length - 1)) return;
                    runs.push({ text:runText(run), format:runFormat(run, p.Ia, shape) });
                    props.push(properties(run.fa));
                });
                if (p.GetAllDrawingObjects().length) fail('UNSUPPORTED_CONTENT');
                // The public wrapper excludes the terminal run, which can be the only run in an empty paragraph.
                if (!runs.length && !text(p)) {
                    var end = p.Ia.aa[p.Ia.aa.length - 1];
                    runs.push({ text:'', format:runFormat(end, p.Ia, shape) });
                }
                if (runs.map(function (run) { return run.text; }).join('') !== text(p)) fail('UNSUPPORTED_CONTENT');
                var bullet = p.Ia.ym(false).Fb.Oe, type = bullet && bullet.Vg && bullet.Vg.type;
                var numbering = null;
                if (type === AscFormat.ima) {
                    var schemes = ['alphaLcParenBoth','alphaLcParenR','alphaLcPeriod','alphaUcParenBoth','alphaUcParenR','alphaUcPeriod',
                        'arabic1Minus','arabic2Minus','arabicDbPeriod','arabicDbPlain','arabicParenBoth','arabicParenR','arabicPeriod','arabicPlain',
                        'circleNumDbPlain','circleNumWdBlackPlain','circleNumWdWhitePlain','ea1ChsPeriod','ea1ChsPlain','ea1ChtPeriod','ea1ChtPlain',
                        'ea1JpnChsDbPeriod','ea1JpnKorPeriod','ea1JpnKorPlain','hebrew2Minus','hindiAlpha1Period','hindiAlphaPeriod','hindiNumParenR',
                        'hindiNumPeriod','romanLcParenBoth','romanLcParenR','romanLcPeriod','romanUcParenBoth','romanUcParenR','romanUcPeriod',
                        'thaiAlphaParenBoth','thaiAlphaParenR','thaiAlphaPeriod','thaiNumParenBoth','thaiNumParenR','thaiNumPeriod'];
                    numbering = { scheme:schemes[bullet.Vg.TD] || 'unsupported', start:bullet.Vg.AD == null ? 1 : bullet.Vg.AD };
                }
                paragraphs.push(Object.assign({ index: i, text: text(p), alignment: p.GetParaPr().GetJc(),
                    level:p.Ia.ym(false).Fb.nc == null ? 0 : p.Ia.ym(false).Fb.nc, numbering:numbering,
                    hyperlinks:paragraphLinks(p),
                    bulletCharacter:type === AscFormat.kra ? bullet.Vg.Rz : null,
                    list:listKind(bullet), runs: runs }, paragraphFormat(p.Ia.ym(false).Fb.dc ? p.Ia.ym(false).Fb : p.Ia.fa, p.Ia.fa, shape)));
                raw.push({ paragraph: properties(p.Ia.fa), mark: properties(p.Ia.ib.qa), runs: props });
            }
            return { text: paragraphs.map(function (p) { return p.text; }).join(String.fromCharCode(10)),
                paragraphs: paragraphs, raw: raw, geometry: geometry(shape), localGeometry: !!localTransform(shape),
                bodyProperties:shape.Yc?.Sm ? properties(shape.Yc.Sm) : null, binary: doc ? fragment(shape) : null };
        }
        function signature(state) {
            return 'pptx-v1:' + sha256(new window.TextEncoder().encode(JSON.stringify(canonical(state))));
        }
        function sha256(bytes) {
            var words = [], length = bytes.length;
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
            return hash.map(function (n) { return ('00000000' + (n >>> 0).toString(16)).slice(-8); }).join('');
        }
        function localTransform(shape) { return shape.la && shape.la.kb; }
        function inheritedTransform(shape) {
            if (shape.group || !shape.hu || !shape.hu() || !shape.gG) return null;
            // A placeholder without a local transform uses the matching layout or master placeholder.
            for (var parent of shape.gG()) {
                var transform = parent && localTransform(parent);
                if (transform && transform.xY()) return transform;
            }
            return null;
        }
        function rotation(shape) {
            var transform = localTransform(shape) || inheritedTransform(shape), value = transform && transform.ke;
            return value == null ? 0 : (value * 180 / Math.PI % 360 + 360) % 360;
        }
        function imageHash(shape) { return mediaHash(shape.zo.qj); }
        function imagePixels(shape) { return request.imageKeys?.[shape.zo.qj]?.pixels; }
        function mediaHash(source) {
            var image = request.imageKeys?.[source];
            if (image) return image.hash;
            if (typeof source !== 'string' || !source.startsWith('data:image/')) return null;
            var bytes = window.atob(source.slice(source.indexOf(',') + 1));
            return sha256(Array.from(bytes).map(function (c) { return c.charCodeAt(0); }));
        }
        var orientationFields = { rotation:'ke', flipH:'Gg', flipV:'Hg' };
        function orientation(shape) {
            var transform = localTransform(shape) || inheritedTransform(shape);
            return { rotation:rotation(shape), flipH:!!transform?.Gg, flipV:!!transform?.Hg };
        }
        var arrowTypes = ['none', 'arrow', 'diamond', 'oval', 'stealth', 'triangle'];
        function lineEnds(shape) {
            var line = shape.la.Ig || shape.ad, transform = shape.transform;
            function point(x, y) {
                return { x:transform.Sb(x, y) * 72 / 25.4, y:transform.Rb(x, y) * 72 / 25.4 };
            }
            return { start:point(0, 0), end:point(shape.ab, shape.bb),
                startArrow:arrowTypes[line?.Sq?.type || 0], endArrow:arrowTypes[line?.Ko?.type || 0] };
        }
        function drawings(shapes, trees) {
            return shapes.flatMap(function (shape) {
                return [shape].concat(drawings(trees?.['group:' + shape.Ya] || shape.Kc || [], trees));
            });
        }
        function geometry(shape) {
            var transform = localTransform(shape) || inheritedTransform(shape);
            function points(field) { return transform && Number.isFinite(transform[field]) ? transform[field] * 72 / 25.4 : null; }
            return { x: points('Ok'), y: points('Yk'), width: points('ab'), height: points('bb') };
        }
        function geometryMatches(current, expected, keys) {
            return keys.every(function (key) {
                var a = current[key], b = expected[key];
                return Number.isFinite(a) && Number.isFinite(b) && Math.abs(a - b) <= 0.001;
            });
        }
        function drawingBinary(shape) {
            var writer = new AscCommon.JDb(); writer.le(0); writer.tQb({ name:'', qs:null, Kc:[shape] }); writer.xe();
            return writer.pka();
        }
        var chartTypes = { column:'bar', line:'lineNormal', pie:'pie' };
        function chartType(shape) {
            return Object.keys(chartTypes).find(function (kind) { return shape.lz() === AscFormat.u5g(chartTypes[kind]); }) || 'unsupported';
        }
        function chartText(title) {
            var body = title?.Ab?.Ne || title?.Yc;
            return body ? body.content.aa.map(function (p) { return p.aa.map(runText).join(''); }).join('\n') : null;
        }
        function chartRead(shape) {
            var model = shape.Ma, plot = model.oc.ge[0], series = shape.xB();
            return { chartType:chartType(shape), categories:series[0]?.EL(series[0].dB().length) || [],
                series:series.map(function (slot) {
                    var title = slot.Ab;
                    return { name:title?.Dm?.gL?.Dg[0]?.val ?? title?.val ?? '', values:slot.dB().map(function (point) { return point.val; }),
                        categories:slot.EL(slot.dB().length), color:fillValue(shape.lz() === AscFormat.u5g('lineNormal') ? slot.la?.Ig?.vb : slot.la?.vb) };
                }), title:chartText(model.title), legend:model.Uf ? (model.Uf.MB ? 'other' : ['none','left','top','right','bottom'][model.Uf.yig()] || 'other') : 'none', xAxisTitle:chartText(model.oc.RHa()?.title), yAxisTitle:chartText(model.oc.YHa()?.title),
                dataLabels:[plot.oe].concat(plot.Ub.map(function (slot) { return slot.oe; })).some(function (labels) {
                    return labels && (labels.ZF || labels.VG || labels.Y3 || labels.WG || labels.n4a);
                }) };
        }
        function editChart(target, op, before) {
            var shape = target.shape, type = op.chartType || before.chartType;
            var categories = op.categories || before.categories, series = op.series || before.series;
            var dataChanged = !equal(categories, before.categories) || !equal(series.map(function (item) { return [item.name, item.values]; }),
                before.series.map(function (item) { return [item.name, item.values]; }));
            if (shape.Ma.oc.ge.length !== 1 || before.chartType === 'unsupported') fail('UNSUPPORTED_CHART');
            if ((dataChanged || op.chartType) && (!categories.length || !series.length || series.some(function (item) {
                return item.values.length !== categories.length || item.values.some(function (value) { return !Number.isFinite(value); });
            }) || before.series.some(function (item) { return !equal(item.categories, before.categories); })
                || type === 'pie' && (series.length !== 1 || series[0].values.some(function (value) { return value < 0; })))) fail('INVALID_CHART_DATA');
            if (type === 'pie' && (op.xAxisTitle !== undefined || op.yAxisTitle !== undefined)) fail('PIE_HAS_NO_AXES');
            if (op.seriesColors?.some(function (item) { return item.seriesIndex >= series.length; })) fail('CHART_SERIES_NOT_FOUND');
            var images = []; shape.kJ(images);
            if (images.length) fail('UNSUPPORTED_CHART');
            if (dataChanged) {
                // The native embedded-workbook writer uses the series reference and cache together.
                // Keep the original worksheet references when the data rectangle is unchanged.
                var old = shape.xB(), sameSize = categories.length === before.categories.length && series.length === old.length;
                var data = series.map(function (item, index) {
                    var row = new AscFormat.Bw(), col = columnName(index + 1), slot = sameSize && old[index];
                    function points(values) { return values.map(function (val) { return { val:val, Hja:'General', Ska:false, eA:false }; }); }
                    row.G7 = { xn:(slot?.Qi?.Dm || slot?.Qi?.Cj)?.f || 'Sheet1!$A$2:$A$' + (categories.length + 1), Km:points(categories) };
                    row.bT = { xn:slot?.Ab?.Dm?.f || 'Sheet1!$' + col + '$1', Km:points([item.name]) };
                    row.Bc = { xn:slot?.val?.Cj?.f || 'Sheet1!$' + col + '$2:$' + col + '$' + (categories.length + 1), Km:points(item.values) };
                    return row;
                });
                old.slice(series.length).forEach(function (slot) { slot.remove(); });
                var plot = shape.Ma.oc.ge[0];
                data.forEach(function (item, index) {
                    var slot = plot.Ub[index];
                    if (!slot) { slot = plot.$ea(); slot.im(index); slot.dK(index); plot.LVc(slot); }
                    slot.h1a(item, true);
                });
            }
            if (type !== before.chartType) {
                shape.aeb(AscFormat.u5g(chartTypes[type]));
                // The native line conversion adds the same axes twice. Its renderer then treats the plot as multi-axis.
                var converted = shape.Ma.oc.ge[0];
                for (var i = converted.he.length - 1; i >= 0; i--) if (converted.he.indexOf(converted.he[i]) !== i) {
                    AscCommon.History.ia(new AscDFH.Pt(converted, AscDFH.m5c, i, [converted.he[i]], false));
                    converted.he.splice(i, 1);
                }
            }
            if (type !== before.chartType && type !== 'pie') shape.Ma.oc.he.forEach(function (axis) {
                // OOXML defaults scaling to minMax, but the native plot clip needs it explicitly.
                if (axis.ei.orientation == null) axis.ei.setOrientation(AscFormat.Nv);
            });
            if (op.title !== undefined && op.title !== before.title) AscFormat.g9d(shape, op.title, 14);
            if (op.xAxisTitle !== undefined && op.xAxisTitle !== before.xAxisTitle) AscFormat.f9d(shape, op.xAxisTitle, 12);
            if (op.yAxisTitle !== undefined && op.yAxisTitle !== before.yAxisTitle) AscFormat.l9d(shape, op.yAxisTitle, 12);
            if (op.legend !== undefined && op.legend !== before.legend) AscFormat.xRe(shape, op.legend);
            var plot = shape.Ma.oc.ge[0], slots = shape.xB();
            if (op.dataLabels !== undefined && op.dataLabels !== before.dataLabels) {
                slots.forEach(function (slot) { if (slot.oe) slot.Hs(null); });
                if (op.dataLabels) {
                    AscFormat.q9d(shape, 0, 0, 1, false);
                    plot.oe.USa(window.Asc.c_oAscChartDataLabelsPos.bestFit);
                } else if (plot.oe) plot.Hs(null);
            }
            var colors = new Map((op.seriesColors || []).map(function (item) { return [item.seriesIndex, item.color]; }));
            slots.forEach(function (slot, i) {
                var color = colors.get(i), props = slot.la;
                if (color === before.series[i]?.color) color = undefined;
                // The native column-to-line conversion omits the series stroke on imported charts.
                var needsStroke = type === 'line' && (type !== before.chartType || i >= before.series.length) && !props?.Ig?.vb;
                if (!color && !needsStroke) return;
                props = props?.mb() || new AscFormat.dh();
                if (type === 'line') {
                    var line = props.Ig || new AscFormat.Uq();
                    line.vb = color ? makeFill(color).zl : props.vb?.mb() || Api.CreateSolidFill(Api.CreateSchemeColor('accent' + (i % 6 + 1))).zl;
                    if (line.w == null) line.w = 25400;
                    props.Nn(line);
                } else props.Xf(makeFill(color).zl);
                slot.ig(props);
            });
            shape.AY();
        }
        function withoutGeometry(shape) {
            var drawing = Object.assign(Object.create(shape), { la:Object.assign(Object.create(shape.la), { kb:null }) });
            if (shape.Kc) drawing.Kc = shape.Kc.map(function (child) { return withoutGeometry(child); });
            return drawing;
        }
        function shapeExpected(shape) {
            return signature([String(shape.Ya), drawingBinary(shape)]);
        }
        function fillValue(value) {
            if (!value || !value.fill) return null;
            if (value.fill.type === window.Asc.c_oAscFill.FILL_TYPE_NOFILL) return 'none';
            if (value.fill.type !== window.Asc.c_oAscFill.FILL_TYPE_SOLID) return null;
            var nativeColor = value.fill.color;
            // CUniColor.RGBA is an uncomputed cache on newly created fills in this SDK.
            // Only unmodified RGB colors have a context-free value to report here.
            if (!nativeColor || !nativeColor.color || (nativeColor.Be
                    && (!Array.isArray(nativeColor.Be.Be) || nativeColor.Be.Be.length))
                    || nativeColor.color.type !== window.Asc.c_oAscColor.COLOR_TYPE_SRGB) return null;
            var color = nativeColor.color.RGBA;
            return color && [color.R, color.G, color.B].every(Number.isFinite)
                ? '#' + [color.R, color.G, color.B].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('') : null;
        }
        function paint(value, context) {
            if (!value || !value.fill) return null;
            var fill = value.fill, types = window.Asc.c_oAscFill;
            if (fill.type === types.FILL_TYPE_NOFILL) return { kind:'none' };
            if (fill.type === types.FILL_TYPE_GRAD) {
                return { kind:fill.path ? 'radial' : 'linear', angle:fill.so ? fill.so.angle / 60000 : undefined,
                    stops:fill.te.map(function (stop) { return { position:stop.ua / 1000, paint:colorPaint(stop.color, context) }; }) };
            }
            if (fill.type === types.FILL_TYPE_BLIP) return { kind:'picture', imageHash:mediaHash(fill.qj), mode:fill.iA ? 'tile' : 'stretch' };
            if (fill.type === types.FILL_TYPE_PATT) return { kind:'pattern', pattern:AscCommon.ife[fill.LP],
                foreground:colorPaint(fill.Ho, context), background:colorPaint(fill.pp, context) };
            if (fill.type !== types.FILL_TYPE_SOLID) return { kind:'unsupported' };
            return colorPaint(fill.color, context, value.Sj);
        }
        function colorPaint(color, context, opacity) {
            var source = color && color.color;
            if (!source || ![window.Asc.c_oAscColor.COLOR_TYPE_SRGB, window.Asc.c_oAscColor.COLOR_TYPE_SYS,
                    window.Asc.c_oAscColor.COLOR_TYPE_PRST, window.Asc.c_oAscColor.COLOR_TYPE_SCHEME].includes(source.type))
                return { kind:'unsupported' };
            // Theme and preset colors keep an uncomputed black cache on direct properties.
            // Resolve a copy in the owning slide's context; never mutate the document to observe it.
            if (source.type === window.Asc.c_oAscColor.COLOR_TYPE_SCHEME && (!context.Sd || source.id === 14))
                return { kind:'unsupported' };
            var resolved = source.mb();
            resolved.wf(context.Sd, context.fi, context.Ie, context.Aj);
            var rgba = resolved.RGBA;
            if (!rgba || ![rgba.R,rgba.G,rgba.B].every(Number.isFinite)) return { kind:'unsupported' };
            var modifiers = (color.Be && color.Be.Be || []).map(function (m) { return { name:m.name, value:m.val }; });
            if (opacity != null && !modifiers.some(function (m) { return m.name === 'alpha'; }))
                modifiers.push({ name:'alpha', value:Math.round(opacity / 255 * 100000) });
            var result = { kind:'solid', base:'#' + [rgba.R,rgba.G,rgba.B].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join(''), modifiers:modifiers };
            if (source.type === window.Asc.c_oAscColor.COLOR_TYPE_SYS) result.system = source.id;
            return result;
        }
        var arrowSizes = ['lg', 'med', 'sm'];
        var lineStyleKeys = ['lineColor','lineWidth','lineDash','lineTransparency','startArrow','endArrow','startArrowSize','endArrowSize'];
        var shapeStyleKeys = ['fill','shadow'].concat(lineStyleKeys);
        function arrowSize(arrow) {
            return { width:arrowSizes[arrow.w ?? 1], length:arrowSizes[arrow.Rk ?? 1] };
        }
        function style(shape) {
            var line = shape.la && (shape.la.Ig || shape.ad), context = shape.Sp();
            var fill = shape.la && (shape.la.vb || shape.pd), shadow = shape.la?.gba?.w0?.Afa;
            return { fill:fillValue(fill), lineColor:fillValue(line && line.vb),
                fillPaint:paint(fill, context), linePaint:paint(line && line.vb, context),
                lineWidth:line && Number.isFinite(line.w) ? line.w / 12700 : null,
                lineDash:line ? borderDashes[line.ZJ] || 'solid' : undefined,
                startArrow:arrowTypes[line?.Sq?.type || 0], endArrow:arrowTypes[line?.Ko?.type || 0],
                startArrowSize:line?.Sq?.type ? arrowSize(line.Sq) : undefined,
                endArrowSize:line?.Ko?.type ? arrowSize(line.Ko) : undefined,
                shadow:shadow ? { paint:colorPaint(shadow.color, context), blur:(shadow.VU ?? 0) / 12700,
                    distance:(shadow.jz ?? 0) / 12700, angle:(shadow.dir ?? 0) / 60000 } : null };
        }
        function background(page) {
            var value = page.rg.qs?.JB?.vb || page.aDe;
            if (!value) return { fill:null, fillPaint:null };
            var context = page.gq ? { Sd:page.gq, Aj:page } : page.Sp();
            context.Sd = context.Aj?.gq;
            return { fill:fillValue(value), fillPaint:paint(value, context) };
        }
        // Values are the editor's c_oAscSlideTransitionTypes and c_oAscSlideTransitionParams.
        var sides = [['from-left', 0], ['from-top', 1], ['from-right', 2], ['from-bottom', 3]];
        var transitionEffects = { none:{ type:0, variants:[] },
            fade:{ type:1, variants:[['smooth', 0], ['through-black', 1]] },
            push:{ type:2, variants:sides }, wipe:{ type:3, variants:sides },
            split:{ type:4, variants:[['vertical-in', 8], ['vertical-out', 9], ['horizontal-in', 10], ['horizontal-out', 11]] },
            uncover:{ type:5, variants:sides.concat([['from-top-left', 4], ['from-top-right', 5], ['from-bottom-left', 6], ['from-bottom-right', 7]]) },
            cover:{ type:6, variants:sides.concat([['from-top-left', 4], ['from-top-right', 5], ['from-bottom-left', 6], ['from-bottom-right', 7]]) },
            clock:{ type:7, variants:[['clockwise', 0], ['counterclockwise', 1], ['wedge', 2]] },
            zoom:{ type:8, variants:[['in', 0], ['out', 1], ['zoom-and-rotate', 2]] } };
        function transitionEffect(type) {
            return Object.keys(transitionEffects).find(function (name) { return transitionEffects[name].type === type; });
        }
        function transitionFields(slide) {
            var t = slide.transition;
            return t ? { jQ:t.jQ, Yu:t.Yu, nga:t.nga, XTa:t.XTa, VTa:t.VTa, WTa:t.WTa, Aub:t.Aub } : null;
        }
        function transitionRead(fields) {
            if (!fields) return { effect:'none', variant:null, duration:null, advanceOnClick:true, advanceAfter:null };
            var effect = transitionEffect(fields.jQ) || 'unsupported';
            var variant = effect === 'unsupported' ? null : transitionEffects[effect].variants.find(function (item) { return item[1] === fields.Yu; });
            return { effect:effect, variant:variant ? variant[0] : null, duration:fields.nga / 1000,
                advanceOnClick:fields.XTa !== false, advanceAfter:fields.VTa ? fields.WTa / 1000 : null };
        }
        var transitionLabels = { none:'无切换', fade:'淡入', push:'推入', wipe:'擦除', split:'分割', uncover:'揭开', cover:'覆盖', clock:'时钟', zoom:'缩放',
            smooth:'平滑', 'through-black':'经由黑色', 'from-left':'自左侧', 'from-top':'自顶部', 'from-right':'自右侧', 'from-bottom':'自底部',
            'from-top-left':'自左上', 'from-top-right':'自右上', 'from-bottom-left':'自左下', 'from-bottom-right':'自右下',
            'vertical-in':'垂直收缩', 'vertical-out':'垂直展开', 'horizontal-in':'水平收缩', 'horizontal-out':'水平展开',
            clockwise:'顺时针', counterclockwise:'逆时针', wedge:'楔形', in:'放大', out:'缩小', 'zoom-and-rotate':'缩放并旋转', unsupported:'不支持的效果' };
        function transitionText(fields) {
            var value = transitionRead(fields);
            return transitionLabels[value.effect] + (value.variant ? '·' + transitionLabels[value.variant] : '') + (value.effect === 'none' ? '' : ' ' + value.duration + ' 秒')
                + (value.advanceOnClick ? '，单击换页' : '') + (value.advanceAfter === null ? '' : '，' + value.advanceAfter + ' 秒后自动换页');
        }
        var slideCommentOps = ['add_slide_comment', 'reply_slide_comment', 'resolve_slide_comment', 'delete_slide_comment'];
        function sectionsRead(order) {
            order = order || native.Le;
            return (native.docsysSections || []).map(function (section) {
                return { id:section.id, name:section.name, slides:order.flatMap(function (slide, index) {
                    return section.slides.includes(String(slide.Ya)) ? [{ id:String(slide.Ya), index:index }] : [];
                }) };
            });
        }
        function sectionsExpected() {
            return signature(sectionsRead().map(function (section) {
                return [section.id, section.name, section.slides.map(function (page) { return page.id; }).sort()];
            }));
        }
        function sectionState(order) {
            return sectionsRead(order).map(function (section) {
                return { id:section.id, name:section.name, slides:section.slides.map(function (page) { return page.index; }) };
            });
        }
        function setSection(op) {
            var sections = native.docsysSections.map(function (section) {
                return { id:section.id, name:section.name, slides:section.slides.slice() };
            });
            var section = sections.find(function (item) { return item.id === op.sectionId; });
            if (op.sectionAction === 'add') {
                section = { id:'{' + window.crypto.randomUUID().toUpperCase() + '}', name:op.sectionName, slides:[] };
                sections.push(section);
            } else if (!section) fail('SECTION_NOT_FOUND');
            if (op.sectionAction === 'rename') section.name = op.sectionName;
            if (op.sectionAction === 'remove') sections.splice(sections.indexOf(section), 1);
            if (op.slideIds) {
                if (op.slideIds.some(function (id) { return !native.Le.some(function (page) { return String(page.Ya) === id; }); })) fail('SLIDE_NOT_FOUND');
                sections.forEach(function (item) {
                    if (item !== section) item.slides = item.slides.filter(function (id) { return !op.slideIds.includes(id); });
                });
                section.slides = Array.from(new Set(section.slides.concat(op.slideIds)));
            }
            if (!equal(sections, native.docsysSections)) {
                native.Nga(AscDFH.hod);
                native.docsysSetSections(sections);
            }
            return section.id;
        }
        // PresentationML timing class codes: emphasis 0, entrance 1, exit 2.
        var animationPresets = { appear:[1,1], fade:[1,10], 'fly-in':[1,2], wipe:[1,22], zoom:[1,23], pulse:[0,26], grow:[0,6], 'fade-out':[2,10] };
        var animationTriggers = { click:2, 'with-previous':7, 'after-previous':0 };
        var animationDirections = { 'from-bottom':[1,'Bottom','up'], 'from-left':[2,'Left','right'],
            'from-right':[8,'Right','left'], 'from-top':[4,'Top','down'] };
        function timingBinary(slide) {
            if (!slide.timing) return null;
            var writer = new AscCommon.JDb();
            slide.timing.bvc(writer);
            var binary = writer.pka();
            return binary === '+vsBAgAAAPr7' ? null : binary;
        }
        function timingRecord(slide) {
            if (!timingBinary(slide)) return null;
            return new AscFormat.docsysTimingHistory(slide.timing).encode();
        }
        function animationNodes(timing) {
            var result = [];
            function visit(list) {
                if (!list) return;
                list.list.forEach(function (node) {
                    var time = node.y1b();
                    if (time.vIe !== null && time.P_e !== null) result.push({ node:node, time:time, list:list });
                    else { visit(time.Nmd); visit(time.Ive); }
                });
            }
            visit(timing?.cqb);
            return result;
        }
        function animationDetails(slide) {
            var names = new Map(drawings(slide.rg.Kc).map(function (shape) { return [shape.Ya, persistent(shape).name]; }));
            return animationNodes(slide.timing).map(function (entry) {
                var time = entry.time, targets = new Set(), durations = [];
                entry.node.QFc(function (item) {
                    if (item.PQ) { targets.add(item.PQ.UEe()); durations.push(Number(item.PQ.Dva.Xvd)); }
                    return false;
                });
                var effect = Object.keys(animationPresets).find(function (name) { return equal(animationPresets[name], [time.vIe,time.P_e]); });
                var direction = ['fly-in','wipe'].includes(effect) && Object.keys(animationDirections).find(function (name) { return animationDirections[name][0] === time.Q_e; });
                var shapeIds = Array.from(targets).filter(Boolean);
                return { effect:effect, shapeIds:shapeIds,
                    targets:shapeIds.map(function (id) { return { shapeId:String(id), name:names.get(id) ?? null }; }),
                    trigger:Object.keys(animationTriggers).find(function (name) { return animationTriggers[name] === time.nodeType; }),
                    direction:direction || undefined, duration:(Math.max(0, ...durations.filter(Number.isFinite)) || Number(time.Xvd) || 0) / 1000,
                    delay:Number(time.AAc?.list[0]?.delay || 0) / 1000 };
            });
        }
        function animationFields(animation) {
            var fields = {};
            if (animation.shapeIds.length === 1) fields.shapeId = String(animation.shapeIds[0]);
            if (animation.effect) fields.animationEffect = animation.effect;
            if (animation.trigger) fields.trigger = animation.trigger;
            if (animation.direction) fields.direction = animation.direction;
            if (animation.duration >= 0.001 && animation.duration <= 60) fields.duration = animation.duration;
            if (animation.delay >= 0 && animation.delay <= 60) fields.delay = animation.delay;
            return fields;
        }
        var animationFieldNames = ['shapeId','animationEffect','trigger','direction','duration','delay'];
        function animationTiming(slide, op, shape, existing) {
            if (op.animationAction === 'change' && existing && op.toIndex === undefined) {
                var fields = animationFields(existing);
                if (animationFieldNames.every(function (key) { return !(key in op) || op[key] === fields[key]; })) return slide.timing;
            }
            var F = AscFormat, timing = timingBinary(slide) && slide.timing.mb(), records = animationNodes(timing);
            function children(time, nodes) {
                var list = new F.P3g(); time.n_h(list);
                (nodes || []).forEach(function (node, i) { list.FGh(i, node); });
                return list;
            }
            function timeNode(Ctor, id, type) {
                var node = new Ctor(), time = new F.N3g();
                node.Zyd(time); time.ow(id); if (type !== null) time.g0h(type);
                return node;
            }
            function condition(delay, event) {
                var list = new F.T3g(), item = new F.S3g();
                item.u_h(String(delay)); if (event !== undefined) item.F_h(event); list.FGh(0, item);
                return list;
            }
            var sequence = timing?.dUe()?.KIb().find(function (node) { return node.bHe(); });
            if (!timing) {
                timing = new F.aBc(); var top = new F.R4g(), root = timeNode(F.o4g, 1, 6);
                timing.Y0e(top); top.FGh(0, root); root.Dva.A_h('indefinite'); root.Dva.A0h(1);
                sequence = timeNode(F.y4g, 2, 5); sequence.Dva.A_h('indefinite');
                sequence.t0h(condition(0, 9)); sequence.e0h(condition(0, 8));
                children(root.Dva, [sequence]); children(sequence.Dva);
            }
            var current = records[op.animationIndex], list = sequence?.Dva.Nmd;
            if (!list || records.some(function (entry) { return entry.list !== list; })) fail('ANIMATION_SEQUENCE_UNSUPPORTED');
            if (op.animationAction !== 'add' && !current) fail('ANIMATION_NOT_FOUND');
            var position = op.toIndex ?? (current ? list.list.indexOf(current.node) : list.list.length);
            if (position > list.list.length - (current ? 1 : 0)) fail('ANIMATION_NOT_FOUND');
            if (current) list.SDi(list.list.indexOf(current.node));
            if (op.animationAction === 'remove') return !list.list.length && !timing.H8d?.list.length ? null : timing;
            if (op.animationAction === 'move') { list.FGh(position, current.node); return timing; }
            var ids = [2];
            timing.QFc(function (entry) { if (Number.isInteger(entry.id)) ids.push(entry.id); return false; });
            var id = Math.max(...ids), effect = op.animationEffect ?? existing?.effect;
            var trigger = op.trigger ?? existing?.trigger ?? 'click', preset = animationPresets[effect];
            if (!preset || !(trigger in animationTriggers)) fail('ANIMATION_SEQUENCE_UNSUPPORTED');
            var targetId = shape ? shape.Ya : existing.shapeIds[0];
            if (!targetId || !shape && existing.shapeIds.length !== 1) fail('ANIMATION_SEQUENCE_UNSUPPORTED');
            var direction = ['fly-in','wipe'].includes(effect) ? animationDirections[op.direction ?? existing?.direction ?? 'from-bottom'] : null;
            var duration = Math.round((op.duration ?? existing?.duration ?? (effect === 'appear' ? 0.001 : 0.5)) * 1000);
            var delay = Math.round((op.delay ?? existing?.delay ?? 0) * 1000);
            var effectNode = timeNode(F.o4g, ++id, animationTriggers[trigger]), clock = effectNode.Dva;
            clock.Xf(1); clock.p0h(preset[0]); clock.q0h(preset[1]); clock.r0h(direction ? direction[0] : 0);
            clock.O0h(condition(delay));
            function behavior(node, ms, attribute) {
                var beh = new F.L3g(), timer = new F.N3g(), target = new F.N4g(), drawing = new F.C4g();
                node.Mjb(beh); beh.Zyd(timer); timer.ow(++id); timer.A_h(String(ms)); timer.Xf(1);
                beh.Uue(target); target.L0h(drawing); drawing.Ygd(targetId);
                if (attribute) {
                    var attrs = new F.B3g(), name = new F.A3g();
                    name.wuc(attribute); attrs.FGh(0, name); beh.RZh(attrs);
                }
                return node;
            }
            function visibility(value, ms) {
                var node = behavior(new F.z4g(), ms, 'style.visibility'), variant = new F.y3g();
                variant.P0h(value); node.Bnb(variant); return node;
            }
            var leaves = [];
            if (preset[0] === 1) leaves.push(visibility('visible', effect === 'appear' ? duration : 1));
            if (effect === 'fade' || effect === 'fade-out' || effect === 'fly-in' || effect === 'wipe') {
                var filter = effect === 'fly-in' ? 'slide(from' + direction[1] + ')' : effect === 'wipe' ? 'wipe(' + direction[2] + ')' : 'fade';
                var node = behavior(new F.u3g(), duration); node.H_h(filter); node.d1h(effect === 'fade-out' ? 1 : 0); leaves.push(node);
            }
            if (['zoom','pulse','grow'].includes(effect)) {
                var node = behavior(new F.x3g(), duration), scale = new F.F4g();
                if (effect === 'zoom') { scale.x = 0; scale.y = 0; node.hGb(scale); scale = new F.F4g(); }
                scale.x = scale.y = effect === 'zoom' ? 100000 : effect === 'pulse' ? 110000 : 150000;
                node.Bnb(scale);
                if (effect === 'pulse') node.PQ.Dva.UZh(true);
                leaves.push(node);
            }
            children(clock, leaves); list.FGh(position, effectNode);
            return timing;
        }
        function showSlide(slide, visible) {
            slide.U0e(visible);
            native.pb.NW(native.Le.indexOf(slide), slide);
            native.pb.TS(false, false);
        }
        function commentState(comment) {
            return { data:JSON.parse(JSON.stringify(comment.qb)), x:comment.x, y:comment.y };
        }
        function commentValue(data) {
            return { text:data.h0, author:data.rQ, time:new Date(Number(data.v_)).toISOString(),
                resolved:!!data.o4, replies:data.WJ.map(commentValue) };
        }
        function commentRead(comment) {
            return Object.assign({ id:String(comment.Ya), expected:signature(commentSemantic(comment.qb)),
                position:{ x:comment.x * 72 / 25.4, y:comment.y * 72 / 25.4 } }, commentValue(comment.qb));
        }
        function commentSemantic(data) {
            return [data.rXb, data.WP, data.rQ, data.h0, Math.floor(Number(data.v_) / 1000), !!data.o4, data.WJ.map(commentSemantic)];
        }
        function sameComment(a, b) {
            // PPTX legacy comment positions are integer units at 22.66 per millimetre.
            return a === b || !!a && !!b && Math.abs(a.x - b.x) * 22.66 < 1.000001 && Math.abs(a.y - b.y) * 22.66 < 1.000001
                && equal(commentSemantic(a.data), commentSemantic(b.data));
        }
        function commentData(saved) {
            return Object.assign(new AscCommon.Xwa(), saved, { WJ:saved.WJ.map(commentData) });
        }
        function newCommentData(text) {
            var api = window.editor, data = new window.Asc.asc_CCommentData(), now = new Date();
            data.asc_putText(text);
            data.asc_putUserName(api.wn.i5b());
            data.asc_putUserId(api.wn.Qka());
            data.asc_putTime(String(now.getTime()));
            // The importer reconstructs the missing secondary timestamp from the timezone bias.
            data.asc_putOnlyOfficeTime(String(now.getTime() - now.getTimezoneOffset() * 60000));
            var nativeData = new AscCommon.Xwa();
            nativeData.htd(data);
            return nativeData;
        }
        function addSlideComment(slide, data, x, y) {
            var comment = new AscCommon.Zua(slide.b2, data);
            comment.setPosition(x, y);
            slide.b2.APa(comment);
            window.editor.Pua(comment.Ib(), data);
            return comment;
        }
        function changeSlideComment(slide, comment, data) {
            slide.b2.ZYc(comment.Ib(), data);
            window.editor.EFc(comment.Ib(), data);
        }
        function cellBody(shape, cell) {
            return { Yc:{ content:cell.aa }, la:shape.la, sourceShape:shape };
        }
        var tableOps = ['insert_slide_table_bands', 'delete_slide_table_bands', 'merge_slide_table_cells', 'split_slide_table_cell', 'set_slide_table_size', 'set_slide_table_cell', 'set_slide_table_cell_format'];
        var borderSides = { left:'Da', top:'Qa', right:'Sa', bottom:'Ta' };
        // Preset line dash enumeration used by the presentation binary codec.
        var borderDashes = ['dash', 'dashDot', 'dot', 'lgDash', 'lgDashDot', 'lgDashDotDot', 'solid', 'sysDash', 'sysDot', 'sysDashDot', 'sysDashDotDot'];
        var cellAlignments = ['top', 'center', 'bottom'];
        function cellAppearance(cell) {
            var raw = cell.oh(false), shade = raw.Mb;
            return { fill:fillValue(shade?.hb), verticalAlignment:cellAlignments[raw.dz] || null };
        }
        function borderAppearance(line) {
            return { color:fillValue(line.hb), width:line.Db * ptPerMm, dash:borderDashes[line.tc - 1] || 'solid' };
        }
        function gridRows(table) {
            var rows = table.aa.map(function (row) {
                var grid = [];
                row.aa.forEach(function (cell, index) {
                    var column = row.Xi(index).Kh, span = cell.pk();
                    for (var offset = 0; offset < span; offset++) grid[column + offset] = {
                        cell:cell, index:index, gridSpan:offset ? 1 : span, rowSpan:1, hMerge:offset > 0, vMerge:cell.jm() === 2 };
                });
                return grid;
            });
            rows.forEach(function (row, r) { row.forEach(function (entry, c) {
                if (entry.vMerge || entry.hMerge) return;
                while (rows[r + entry.rowSpan]?.[c]?.vMerge) entry.rowSpan++;
            }); });
            return rows;
        }
        function columnName(index) {
            var name = '';
            for (var n = index + 1; n > 0; n = Math.floor((n - 1) / 26)) {
                name = String.fromCharCode(65 + (n - 1) % 26) + name;
            }
            return name;
        }
        function columnIndex(name) {
            return Array.from(name).reduce(function (index, letter) { return index * 26 + letter.charCodeAt(0) - 64; }, 0) - 1;
        }
        function tablePoint(address) {
            var parts = /^([A-Z]+)([0-9]+)$/.exec(address);
            return [Number(parts[2]) - 1, columnIndex(parts[1])];
        }
        function tableCell(rows, row, column) {
            var entry = rows[row]?.[column];
            if (!entry) fail('INVALID_TABLE_CELL');
            if (entry.hMerge || entry.vMerge) fail('TABLE_MERGE_CONTINUATION');
            return entry;
        }
        function linkCellBody(shape, address) {
            return cellBody(shape, tableCell(gridRows(shape.Mc), ...tablePoint(address)).cell);
        }
        function tableExpected(shape) {
            return signature([String(shape.Ya), drawingBinary(withoutGeometry(shape))]);
        }
        function tableSnapshot(shape) {
            return { binary:drawingBinary(shape), transform:transformState(localTransform(shape)) };
        }
        function tableRead(shape) {
            var table = shape.Mc;
            return { expected:tableExpected(shape), rowCount:table.aa.length, columnCount:table.Ns.length,
                columnWidths:table.Ns.map(function (width) { return width * ptPerMm; }),
                rows:gridRows(table).map(function (row, r) {
                    var nativeRow = table.aa[r];
                    return { index:r, height:nativeRow.fa.od ? (nativeRow.fa.od.qa + rowInsets(nativeRow)) * ptPerMm : null,
                        cells:row.map(function (entry, c) {
                            var cell = entry.cell, visible = !entry.hMerge && !entry.vMerge;
                            var snapshot = entry.hMerge ? { text:'', paragraphs:[] } : state(cellBody(shape, cell));
                            var shade = visible ? cell.oh(false).Mb : null, borders = {};
                            if (!entry.hMerge) Object.keys(borderSides).forEach(function (side) {
                                var line = cell.fa.qd[borderSides[side]];
                                if (line) borders[side] = Object.assign(borderAppearance(line), { paint:paint(line.hb, shape.Sp()) });
                            });
                            return { row:r, column:c, address:columnName(c) + (r + 1), text:snapshot.text, paragraphs:snapshot.paragraphs,
                                gridSpan:entry.gridSpan, rowSpan:entry.rowSpan, hMerge:entry.hMerge, vMerge:entry.vMerge,
                                borders:borders, ...(visible ? cellAppearance(cell) : {fill:null, verticalAlignment:null}),
                                fillPaint:paint(shade && shade.hb, shape.Sp()) };
                        }) };
                }) };
        }
        function inheritTyping(shape, target, source) {
            var from = content(cellBody(shape, source)).GetElement(0), to = content(cellBody(shape, target)).GetElement(0);
            var dominant = from.Ia.ib.qa, longest = 0;
            for (var i = 0; i < from.GetElementsCount(); i++) {
                var run = from.GetElement(i).qf, length = runText(run).length;
                if (length > longest) { dominant = run.fa; longest = length; }
            }
            to.Ia.ib.py(dominant.La());
            to.Ia.aa.forEach(function (run) { run.Dj(dominant.La()); });
        }
        function setCellWidth(cell, width) {
            var preferred = cell.Rha();
            preferred.W = width;
            preferred.ea = 1; // Fixed width in millimetres.
            cell.q8(preferred);
        }
        function changeTableColumns(shape, rows, position, count, insert) {
            var table = shape.Mc, widths = table.Ns.slice();
            var end = position + count, anchor = Math.max(0, position - 1);
            var addedWidth = widths[anchor];
            var edges = [0];
            widths.forEach(function (width) { edges.push(edges[edges.length - 1] + width); });
            // The native column command snaps to each row's cell edges. Edit the native cells at the exact grid boundary.
            rows.forEach(function (grid, r) {
                var row = table.aa[r];
                if (insert) {
                    var source = grid[anchor].cell;
                    if (grid[position]?.hMerge) {
                        var left = row.Xi(grid[anchor].index).Kh;
                        var width = edges[left + source.pk()] - edges[left];
                        source.p8(source.pk() + count);
                        setCellWidth(source, width + count * addedWidth);
                    } else {
                        var index = grid[position]?.index ?? row.aa.length;
                        for (var n = 0; n < count; n++) {
                            var cell = row.B7(index + n, row, null, true);
                            cell.yra(source.fa, true);
                            setCellWidth(cell, addedWidth);
                            inheritTyping(shape, cell, source);
                        }
                    }
                } else for (var c = grid.length - 1; c >= 0; c--) {
                    var entry = grid[c], right = c + entry.gridSpan;
                    var first = Math.max(c, position), last = Math.min(right, end);
                    if (entry.hMerge || first >= last) continue;
                    if (last - first === entry.gridSpan) row.Htb(entry.index);
                    else {
                        entry.cell.p8(entry.gridSpan - (last - first));
                        setCellWidth(entry.cell, edges[right] - edges[c] - (edges[last] - edges[first]));
                    }
                }
            });
            widths.splice(position, insert ? 0 : count, ...Array(insert ? count : 0).fill(addedWidth));
            table.nna(widths);
            table.s4();
        }
        function tableMutation(shape, op) {
            var t = shape.Mc, rows = gridRows(t), cols = t.Ns.length;
            var transform = localTransform(shape);
            if (op.op.endsWith('_bands')) {
                var [first, last] = op.tableRange.split(':'), rowAxis = /^[0-9]/.test(first);
                var position = rowAxis ? Number(first) - 1 : columnIndex(first);
                var end = rowAxis ? Number(last) - 1 : columnIndex(last);
                var insert = op.op === 'insert_slide_table_bands', count = end - position + 1;
                var length = rowAxis ? rows.length : cols;
                if (count < 1 || count > 400 || position + (insert ? 0 : count) > length || !insert && count === length)
                    fail('INVALID_TABLE_RANGE');
                if (!rowAxis) changeTableColumns(shape, rows, position, count, insert);
                else if (insert) {
                    var anchorIndex = Math.max(0, position - 1), before = position === 0;
                    t.Cc();
                    t.Hc = rows[anchorIndex][0].cell;
                    t.ML(before, count, false);
                    t.aa.slice(position, position + count).forEach(function (row) {
                        row.aa.forEach(function (cell, c) { inheritTyping(shape, cell, rows[anchorIndex][row.Xi(c).Kh].cell); });
                    });
                } else {
                    var edge = position + count;
                    // Native deletion promotes the first surviving continuation but leaves its text empty.
                    for (var r = position; r < edge; r++) rows[r].forEach(function (entry, column) {
                        if (entry.hMerge || entry.vMerge || r + entry.rowSpan <= edge) return;
                        var next = rows[edge][column].cell;
                        next.yra(entry.cell.fa);
                        next.aa.gS(false);
                        next.aa.e7b(entry.cell.aa.aa.map(function (paragraph) { return paragraph.La(next.aa); }));
                    });
                    for (var r = edge - 1; r >= position; r--) t.zw(r);
                }
            } else if (op.op === 'merge_slide_table_cells') {
                var [start, finish] = op.tableRange.split(':').map(tablePoint);
                if (finish[0] < start[0] || finish[1] < start[1] || finish[0] >= rows.length || finish[1] >= cols
                        || finish[0] === start[0] && finish[1] === start[1]) fail('INVALID_TABLE_RANGE');
                var selection = [];
                for (var row = start[0]; row <= finish[0]; row++) for (var column = start[1]; column <= finish[1]; column++) {
                    var entry = rows[row][column];
                    if (column === start[1] && entry.hMerge || row === start[0] && entry.vMerge
                            || column + entry.gridSpan - 1 > finish[1] || row + entry.rowSpan - 1 > finish[0])
                        fail('TABLE_PARTIAL_MERGE');
                    if (entry.hMerge || entry.vMerge) continue;
                    selection.push({ Ra:row, Kb:entry.index });
                }
                if (selection.length === 1) return;
                t.Cc();
                Object.assign(t.Selection, { Ha:true, ea:0, qb:selection });
                t.Selection.ta.Oa = selection[0]; t.Selection.sa.Oa = selection[selection.length - 1];
                if (!t.DQ(true)) fail('TABLE_MERGE_FAILED');
            } else if (op.op === 'split_slide_table_cell') {
                var origin = tableCell(rows, ...tablePoint(op.tableRange));
                if (origin.gridSpan === 1 && origin.rowSpan === 1) fail('TABLE_CELL_NOT_MERGED');
                t.Cc(); t.Hc = origin.cell;
                if (!t.UR(origin.gridSpan, origin.rowSpan, false, true)) fail('TABLE_SPLIT_FAILED');
            } else {
                var widths = op.columnWidths;
                if (widths && widths.length !== cols) fail('INVALID_TABLE_WIDTHS');
                if (op.height !== undefined) {
                    var heights = t.aa.map(function (row) { return row.fa.od.qa + rowInsets(row); });
                    var sum = heights.reduce(function (a, b) { return a + b; }, 0);
                    var sizes = t.aa.map(function (row, i) {
                        return Math.round(op.height / ptPerMm * heights[i] / sum * 36000) / 36000 - rowInsets(row);
                    });
                    if (sizes.some(function (value) { return value < 1; })) fail('TABLE_ROW_HEIGHT_TOO_SMALL');
                    t.aa.forEach(function (row, i) { row.i7(sizes[i], window.Asc.dI); });
                }
                if (widths) {
                    t.nna(widths.map(function (value) { return value / ptPerMm; }));
                    // Native band edits set preferred cell widths. Layout uses them to expand a narrower grid.
                    t.aa.forEach(function (row) {
                        row.aa.forEach(function (cell, index) {
                            setCellWidth(cell, t.XKc(row.Xi(index).Kh, cell.pk()));
                        });
                    });
                }
            }
            t.Cc();
            if (op.op !== 'merge_slide_table_cells' && op.op !== 'split_slide_table_cell') {
                transform.Po(t.Ns.reduce(function (a, b) { return a + b; }, 0));
                if (op.height !== undefined) transform.mp(op.height / ptPerMm);
            }
            shape.zj(); native.kd();
            if (op.op.endsWith('_bands')) transform.mp(shape.bb);
        }
        function tableChangeLabel(shape, op) {
            if (op.op === 'set_slide_table_cell' || op.op === 'set_slide_table_cell_format') {
                var cell = tableCell(gridRows(shape.Mc), ...tablePoint(op.tableRange)).cell;
                var label = op.tableRange;
                if (op.text !== undefined) label += ' · ' + bodyText(content(cellBody(shape, cell)));
                if (op.cellBorders) Object.keys(op.cellBorders).forEach(function (side) {
                    var edge = cell.fa.qd[borderSides[side]];
                    label += ' · ' + {left:'左', top:'上', right:'右', bottom:'下'}[side] + '边框 '
                        + (edge ? shortValue(fillValue(edge.hb)) + ' ' + Math.round(edge.Db * ptPerMm * 100) / 100 + ' 磅 ' + (borderDashes[edge.tc - 1] || '实线') : '默认');
                });
                if (op.text === undefined && !op.cellBorders) label += ' · ' + formatSummary(state(cellBody(shape, cell)));
                return label;
            }
            if (op.op === 'set_shape_geometry') return Object.entries(geometry(shape)).filter(function (entry) {
                return op[entry[0]] !== undefined;
            }).map(function (entry) { return Math.round(entry[1] * 100) / 100; }).join(' / ') + ' 磅';
            if (op.op === 'set_slide_table_size') return [shape.la.kb.ab,shape.la.kb.bb].map(function (mm) {
                return Math.round(mm * ptPerMm * 100) / 100;
            }).join(' × ') + ' 磅';
            if (op.op === 'merge_slide_table_cells' || op.op === 'split_slide_table_cell') {
                var [r, c] = tablePoint(op.tableRange.split(':')[0]);
                var entry = gridRows(shape.Mc)[r]?.[c];
                return entry ? op.tableRange + ' · ' + entry.rowSpan + ' 行 × ' + entry.gridSpan + ' 列' : op.tableRange;
            }
            return shape.Mc.aa.length + ' 行 × ' + shape.Mc.Ns.length + ' 列';
        }
        function rowInsets(row) {
            var top = 0, bottom = 0, topBorder = 0, bottomBorder = 0;
            row.aa.forEach(function (cell) {
                var margins = cell.Au(), borders = cell.KD();
                top = Math.max(top, margins.Qa.W); bottom = Math.max(bottom, margins.Ta.W);
                topBorder = Math.max(topBorder, borders.Qa.Db); bottomBorder = Math.max(bottomBorder, borders.Ta.Db);
            });
            return top + bottom + topBorder / 2 + bottomBorder / 2;
        }
        function formatCell(shape, cell, op) {
            var rangeText = apply(cellBody(shape, cell), Object.assign({}, op, { op:'set_shape_text_format' }));
            var appearance = changedFields({fill:op.fill, verticalAlignment:op.verticalAlignment}, cellAppearance(cell));
            var borders = Object.entries(op.cellBorders || {}).filter(function ([side, value]) {
                var line = cell.fa.qd[borderSides[side]];
                return !line || !equal(borderAppearance(line), Object.assign({dash:'solid'}, value));
            });
            if (Object.keys(appearance).length || borders.length) {
                // Cell formatting uses the same history-backed native properties as the SDK builder.
                var raw = cell.fa.La();
                if (appearance.fill !== undefined) {
                    var shade = cell.oh(false).Mb.La();
                    shade.qa = window.Asc.Lka;
                    shade.hb = makeFill(op.fill).zl;
                    raw.Mb = shade;
                }
                if (appearance.verticalAlignment !== undefined) raw.dz = cellAlignments.indexOf(appearance.verticalAlignment);
                borders.forEach(function ([side, value]) {
                    var key = borderSides[side];
                    var line = cell.KD()[key].La();
                    line.qa = 1;
                    line.hb = makeFill(value.color).zl;
                    line.Db = value.width / ptPerMm;
                    line.tc = value.dash && value.dash !== 'solid' ? borderDashes.indexOf(value.dash) + 1 : 0;
                    raw.qd[key] = line;
                });
                cell.Dj(raw);
            }
            return rangeText;
        }
        function noTiming(slide) {
            // Removing and reinserting a drawing goes through Owa, which removes timing references.
            if (slide.timing) {
                var clock = new AscCommon.JDb(); slide.timing.bvc(clock);
                if (clock.pka() !== '+vsBAgAAAPr7') fail('UNSUPPORTED_TIMING');
            }
        }
        function reorder(slide, shape, index) {
            slide.Owa(slide.rg.Kc.indexOf(shape)); slide.sGb(index, shape);
        }
        function changeGroup(target, grouped) {
            var slide = target.slide, controller = slide.An, tree = slide.rg.Kc;
            var members = grouped ? target.members : target.shape.Kc.slice(), group = target.shape;
            noTiming(slide);
            native.Nga(AscDFH.hod);
            if (grouped) {
                group = controller.Knd(members);
                members.forEach(function (shape) { slide.Owa(tree.indexOf(shape)); });
                group.Yd(slide); slide.sGb(undefined, group);
            } else {
                controller.Xh(); controller.yj(group, 0); controller.$1e(); controller.Xh();
            }
            native.kd();
            return { groupId:String(group.Ya), memberIds:members.map(function (shape) { return String(shape.Ya); }) };
        }
        function rgb(value, transparency) {
            var color = Api.CreateRGBColor(parseInt(value.slice(1, 3), 16), parseInt(value.slice(3, 5), 16), parseInt(value.slice(5), 16));
            if (transparency) setTransparency(color.mcb, transparency);
            return color;
        }
        function setTransparency(color, transparency) {
            if (color.Be) color.Be.Be = color.Be.Be.filter(function (mod) { return mod.name !== 'alpha'; });
            if (transparency) {
                var alpha = new AscFormat.tda();
                alpha.name = 'alpha'; alpha.val = Math.round((100 - transparency) * 1000);
                color.bta(alpha);
            }
        }
        function makeFill(value, mediaPath) {
            if (typeof value === 'string') return value === 'none' ? Api.CreateNoFill() : Api.CreateSolidFill(rgb(value));
            if (value.kind === 'solid') return Api.CreateSolidFill(rgb(value.color, value.transparency));
            if (value.kind === 'picture') return Api.CreateBlipFill(mediaPath, value.mode || 'stretch');
            // The SDK factory's color argument order is reversed in its DrawingML writer.
            if (value.kind === 'pattern') return Api.CreatePatternFill(value.pattern, rgb(value.background), rgb(value.foreground));
            var stops = value.stops.map(function (stop) {
                return Api.CreateGradientStop(rgb(stop.color, stop.transparency), Math.round(stop.position * 1000));
            });
            if (value.kind === 'linear') return Api.CreateLinearGradientFill(stops, Math.round(value.angle * 60000));
            var radial = Api.CreateRadialGradientFill(stops);
            radial.zl.fill.path.path = 0; // DrawingML circle path
            return radial;
        }
        function setBackground(page, op) {
            if (equal(background(page).fill, op.fill)) return;
            var value = new AscFormat.IGb(); value.JB = new AscFormat.UAc();
            value.JB.vb = makeFill(op.fill, op.mediaPath).zl;
            page.yza(value);
        }
        function setOuterShadow(shape, value) {
            if (value === 'none') { shape.la.gHa(null); return; }
            var shadow = new AscFormat.G6e();
            shadow.color = rgb(value.color, value.transparency).mcb;
            shadow.VU = Math.round(value.blur * 12700); shadow.jz = Math.round(value.distance * 12700);
            shadow.dir = Math.round(value.angle * 60000); shadow.gz = 0; shadow.rO = false;
            shape.la.gHa(shadow);
        }
        function createLine(slide, op) {
            var scale = 25.4 / 72, x = op.startX * scale, y = op.startY * scale;
            var dx = op.endX * scale - x, dy = op.endY * scale - y;
            var track = new AscFormat.i7a('straightConnector1', x, y, slide.Rs.ns.gq, slide.An, null, null, 0);
            // Endpoint coordinates are literal. Bypass the mouse tool's snapping and minimum drag size.
            Object.assign(track, { ZGa:true, x:Math.min(x, x + dx), y:Math.min(y, y + dy),
                ab:Math.abs(dx), bb:Math.abs(dy), Gg:dx < 0, Hg:dy < 0 });
            var shape = track.Ula(false, slide, null), stroke = Api.CreateStroke((op.lineWidth ?? 1.5) * 12700, makeFill(op.lineColor ?? '#304A63')).cq;
            // The tracker initially sets id=0. Group insertion only assigns an id to the group itself.
            shape.LHa().ow(Math.max(1, ...drawings(slide.rg.Kc).map(function (drawing) { return persistent(drawing).id; })) + 1);
            [['startArrow','Bgd'], ['endArrow','chd']].forEach(function (entry) {
                var type = op[entry[0]];
                if (type === undefined || type === 'none') return;
                var arrow = new AscFormat.Dha(); arrow.LI(arrowTypes.indexOf(type)); stroke[entry[1]](arrow);
            });
            shape.la.Nn(stroke);
            return shape;
        }
        function stableFill(fill) {
            // PPTX import moves a solid color's alpha transform into CUniFill.Sj.
            if (fill?.fill?.type === window.Asc.c_oAscFill.FILL_TYPE_SOLID && fill.Sj != null) {
                fill = fill.mb();
                if (!fill.fill.color.Be?.Be.some(function (mod) { return mod.name === 'alpha'; }))
                    setTransparency(fill.fill.color, 100 - fill.Sj / 255 * 100);
                fill.Sj = null;
            }
            return normalizedFill(fill);
        }
        function backgroundState(value) {
            if (!value) return null;
            if (!value.JB) return properties(value);
            return properties(Object.assign(Object.create(value), {
                JB:Object.assign(Object.create(value.JB), { vb:stableFill(value.JB.vb) })
            }));
        }
        function nativeFields(target, keys) {
            var shape = target.shape, result = {};
            keys.forEach(function (key) {
                if (orientationFields[key]) { result[key] = shape.la.kb[orientationFields[key]] ?? null; return; }
                if (key === 'background') { result[key] = backgroundState(target.slide.rg.qs); return; }
                var value;
                if (key === 'hyperlink') {
                    value = shape.LHa().gfa;
                    // Import supplies an OOXML action for the same native internal URL.
                    if (value?.id?.startsWith(slideJump)) value = Object.assign(Object.create(value), { action:null });
                }
                else if (key === 'image') value = shape.zo;
                else if (key === 'fill') value = stableFill(shape.la.vb);
                else if (key === 'shadow') value = shape.la.gba;
                else if (shape.la.Ig) {
                    var stroke = shape.la.Ig, join = stroke.zH;
                    // PPTX import materializes the default line join, which has no XML element.
                    value = Object.assign(Object.create(stroke), {
                        vb:stableFill(stroke.vb), zH:join?.type === 0 && join.Qw == null ? null : join
                    });
                }
                result[key] = value ? properties(value) : null;
            });
            return result;
        }
        function shapeKind(shape) {
            var type = shape.Yb();
            return type === AscDFH.Tp || type === AscDFH.q7 || shape instanceof AscFormat.J7b ? 'shape' : type === AscDFH.uT || type === AscDFH.Kz ? 'image'
                : type === AscDFH.Cy ? 'group' : type === AscDFH.Cr ? 'chart' : type === AscDFH.By ? 'table' : 'object';
        }
        function structureExpected() {
            return signature(native.Le.map(function (slide) { return String(slide.Ya); }));
        }
        function layouts() {
            return native.QM.flatMap(function (master) { return master.CF; });
        }
        function layoutFor(id) {
            var layout = layouts().find(function (item) { return String(item.Ya) === id; });
            if (!layout) fail('LAYOUT_NOT_FOUND');
            return layout;
        }
        function placeholder(shape) {
            if (!shape.hu || !shape.hu()) return null;
            var type = shape.Nta();
            var kinds = { 0:'body', 3:'centered-title', 5:'date', 6:'footer', 7:'header', 10:'picture', 12:'slide-number', 13:'subtitle', 15:'title' };
            return { kind:type == null ? 'content' : kinds[type] || 'other', index:Number(shape.Lmb() || 0) };
        }
        function noteShape(slide) { return slide.Ry && slide.Ry.Ojh(); }
        function noteState(slide) {
            var shape = noteShape(slide);
            return shape ? state(shape) : null;
        }
        function notesExpected(slide) {
            var shape = noteShape(slide);
            return signature(['notes', String(slide.Ya), shape && content(shape) ? fragment(shape) : null]);
        }
        function layoutExpected(slide) {
            var placeholders = slide.rg.Kc.filter(function (shape) { return placeholder(shape); });
            return signature(['layout', String(slide.Ya), String(slide.Rs.Ya), placeholders.map(function (shape) {
                return [String(shape.Ya), placeholder(shape), content(shape) ? fragment(shape) : null];
            })]);
        }
        function notesRead(slide) {
            var note = { text:'', supported:true, expected:notesExpected(slide) };
            if (!slide.Ry) return note;
            try {
                var saved = noteState(slide);
                note.text = saved ? saved.text : '';
                note.supported = !!saved;
                var extra = slide.Ry.rg.Kc.filter(function (shape) { return !placeholder(shape); });
                if (extra.length) note.otherText = extra.map(function (shape) {
                    if (!content(shape)) fail('UNSUPPORTED_CONTENT');
                    return state(shape).text;
                });
            } catch (error) {
                if (error.message !== 'UNSUPPORTED_CONTENT') throw error;
                note.supported = false;
            }
            return note;
        }
        function addNotes(slide) {
            var notes = AscCommonSlide.lBc();
            notes.iGb(native.qua[0]); notes.uFc(slide); slide.IJb(notes);
            return notes.Ojh();
        }
        function deckSize() { return [Math.round(native.YA() * 36000), Math.round(native.xC() * 36000)]; }
        function requestedSize(op) {
            if (op.preset === '16:9') return [12192000, 6858000];
            if (op.preset === '4:3') return [9144000, 6858000];
            return [Math.round(op.width * 12700), Math.round(op.height * 12700)];
        }
        function schemeFor(name) {
            var scheme = AscCommon.BEe(name);
            if (!scheme) fail('THEME_COLORS_NOT_FOUND');
            return scheme;
        }
        function activeThemes() {
            var used = new Set(native.Le.map(function (slide) { return slide.Rs.ns; }));
            // Moving a slide must not reorder the theme slots in a signature.
            return Array.from(new Set(native.QM.filter(function (master) { return used.has(master); }).map(function (master) { return master.gq; })));
        }
        function schemeState(theme) {
            return properties(theme.eg.NE);
        }
        function availableSchemes() { return AscCommon.JIb.map(function (scheme) { return scheme.name; }); }
        function themeColors() {
            var themes = activeThemes();
            return { names:themes.map(function (theme) { return theme.eg.NE.name; }),
                expected:signature(themes.map(schemeState)) };
        }
        var themeFontFields = { majorLatin:['mJ','cI','uZb','docsysLatinFont'], majorEastAsia:['mJ','lX','xgd','docsysEaFont'],
            minorLatin:['sG','cI','uZb','docsysLatinFont'], minorEastAsia:['sG','lX','xgd','docsysEaFont'] };
        function fontSchemeState(theme) {
            var scheme = theme.eg.bn;
            return Object.fromEntries(Object.entries(themeFontFields).map(function (entry) {
                var slot = scheme[entry[1][0]];
                return [entry[0], [slot[entry[1][1]] || '', slot[entry[1][3]] || {}]];
            }));
        }
        function themeFonts() {
            var themes = activeThemes(), states = themes.map(fontSchemeState);
            return { themes:themes.map(function (theme, index) {
                return Object.assign({ name:theme.name }, Object.fromEntries(Object.entries(states[index]).map(function (entry) {
                    return [entry[0], entry[1][0]];
                })));
            }), expected:signature(states) };
        }
        function setFontScheme(theme, state) {
            var scheme = theme.eg.bn.mb();
            Object.entries(state).forEach(function (entry) {
                var field = themeFontFields[entry[0]], slot = scheme[field[0]];
                slot[field[2]](entry[1][0]); slot[field[3]] = entry[1][1];
            });
            theme.rZb(scheme);
        }
        var themeFontSlots = { majorLatin:'+mj-lt', majorEastAsia:'+mj-ea', minorLatin:'+mn-lt', minorEastAsia:'+mn-ea' };
        function inheritedFontRuns(changed) {
            var counts = Object.fromEntries(Object.keys(changed).map(function (key) { return [key, 0]; }));
            function countText(shape) {
                var doc = content(shape);
                for (var i = 0; doc && i < doc.GetElementsCount(); i++) {
                    var p = doc.GetElement(i);
                    if (p.GetClassType() !== 'paragraph') continue;
                    var theme = p.Ia.Ni();
                    for (var j = 0; j < p.GetElementsCount(); j++) {
                        var run = p.GetElement(j);
                        if (run.GetClassType() !== 'run' || !runText(run.qf)) continue;
                        var sources = runFonts(run.qf, p.Ia).fontSource;
                        Object.keys(counts).forEach(function (key) {
                            if (changed[key].has(theme) && sources?.[key.endsWith('Latin') ? 'font' : 'fontEastAsia'] === themeFontSlots[key]) counts[key]++;
                        });
                    }
                }
            }
            native.Le.concat(native.QM).forEach(function (page) {
                drawings(page.rg.Kc).forEach(function (shape) {
                    if (shapeKind(shape) !== 'table') { countText(shape); return; }
                    gridRows(shape.Mc).forEach(function (row) {
                        row.forEach(function (entry) {
                            if (!entry.hMerge && !entry.vMerge) countText(cellBody(shape, entry.cell));
                        });
                    });
                });
            });
            return counts;
        }
        var masterOps = ['set_master_text_style','set_master_background','insert_master_image','replace_master_image','insert_master_text_box','move_master_object','delete_master_object'];
        var masterStyles = { title:'eka', body:'Nia' };
        function masterStyleRead(master, style) {
            var raw = master.cma?.[masterStyles[style]]?.kp[0]?.nj;
            return { size:raw?.Pb ?? null, bold:raw?.gd ?? null, color:fillValue(raw?.hb) };
        }
        function masterObject(shape) { return !placeholder(shape) && ['shape','image'].includes(shapeKind(shape)); }
        function masterSignature(master) {
            var writer = new AscCommon.JDb(); writer.s2d(master);
            return signature(writer.pka());
        }
        function masterRead(master, index) {
            return { id:String(master.Ya), index:index, name:master.rg.name, theme:master.gq.name, expected:masterSignature(master),
                layouts:master.CF.map(function (layout) { return { id:String(layout.Ya), name:layout.rg.name }; }),
                styles:{ title:masterStyleRead(master, 'title'), body:masterStyleRead(master, 'body') },
                background:background(master),
                objects:master.rg.Kc.map(function (shape) {
                    return Object.assign({ id:String(shape.Ya), type:shapeKind(shape), name:persistent(shape).name,
                        placeholder:placeholder(shape), editable:masterObject(shape), text:preview(describeObject(shape), 200),
                        imageHash:shapeKind(shape) === 'image' ? imageHash(shape) : undefined,
                        pixels:shapeKind(shape) === 'image' ? imagePixels(shape) : undefined }, geometry(shape));
                }) };
        }
        function removeMasterObject(master, index) {
            AscCommon.History.ia(new AscDFH.Pt(master, AscDFH.krg, index, master.rg.Kc.splice(index, 1), false));
        }
        function refreshMaster(master) {
            master.aTg(); master.CF.forEach(function (layout) { layout.aTg(); });
            native.Le.forEach(function (slide) { if (slide.Rs.ns === master) slide.dSe(); });
        }
        function editMaster(target, op) {
            var master = target.master, shape = target.masterShape, index = master.rg.Kc.indexOf(shape);
            var receipt = { masterId:op.masterId };
            if (op.op === 'set_master_text_style' || op.op === 'set_master_background') {
                if (op.op === 'set_master_background') {
                    setBackground(master, op);
                    if (op.fill?.kind === 'picture') receipt.fillImageHash = mediaHash(op.mediaPath);
                } else {
                    var styles = master.cma?.mb() || new AscFormat.$Ke(), key = masterStyles[op.style];
                    styles[key] ||= new AscFormat.Aob();
                    styles[key].kp[0] ||= Api.CreateParagraph().Ia.fa;
                    var raw = styles[key].kp[0].nj ||= Api.CreateParagraph().Ia.ib.qa.La();
                    if (op.size !== undefined) raw.Pb = op.size;
                    if (op.bold !== undefined) raw.gd = op.bold;
                    if (op.color !== undefined) { raw.hb = makeFill(op.color).zl; raw.va = raw.Tg = undefined; }
                    master.E1g(styles);
                }
            } else if (op.op === 'replace_master_image') {
                if (shapeKind(shape) !== 'image') fail('TARGET_NOT_IMAGE');
                var fill = shape.zo.mb(); fill.qj = op.mediaPath; shape.U$(fill);
                Object.assign(receipt, { shapeId:String(shape.Ya), imageHash:imageHash(shape), pixels:imagePixels(shape) });
            } else if (op.op === 'move_master_object') {
                apply(shape, Object.assign({}, op, { op:'set_shape_geometry' }));
            } else if (op.op === 'delete_master_object') {
                removeMasterObject(master, index);
                Object.assign(receipt, deletion('masters.objects', shape.Ya));
            } else {
                var drawing = op.op === 'insert_master_image' ? Api.CreateImage(op.mediaPath, op.width * 12700, op.height * 12700)
                    : Api.CreateShape('rect', op.width * 12700, op.height * 12700, makeFill('none'), Api.CreateStroke(0, makeFill('none')));
                drawing.SetPosition(op.x * 12700, op.y * 12700);
                shape = drawing.fg; shape.Yd(master);
                master.sGb(master.rg.Kc.length, shape);
                if (op.op === 'insert_master_text_box') {
                    shape.DIg(true);
                    apply(shape, { op:'set_shape_text', text:op.text });
                }
                receipt.shapeId = String(shape.Ya);
                if (shapeKind(shape) === 'image') { receipt.imageHash = imageHash(shape); receipt.pixels = imagePixels(shape); }
            }
            refreshMaster(master);
            return receipt;
        }
        var transformSetters = { Ok:'Pj', Yk:'Qj', ab:'Po', bb:'mp', ke:'eI', Gg:'aK', Hg:'bK',
            S8:'kJa', T8:'lJa', nZ:'SSa', oZ:'TSa' };
        function transformState(transform) {
            return transform ? Object.keys(transformSetters).map(function (key) {
                var value = transform[key];
                return typeof value === 'number' && key !== 'ke' ? Math.round(value * 36000) / 36000 : value ?? null;
            }) : null;
        }
        function restoreTransform(shape, saved) {
            var transform = saved && new AscFormat.Hz();
            if (transform) Object.keys(transformSetters).forEach(function (key, index) {
                if (saved[index] != null) transform[transformSetters[key]](saved[index]);
            });
            shape.la.EB(transform);
            if (transform) transform.Yd(shape.la);
            shape.la.ty();
        }
        function geometryState(shape) {
            var box = geometry(shape);
            Object.keys(box).forEach(function (key) { if (box[key] !== null) box[key] = Math.round(box[key] * 12700) / 12700; });
            return { bounds:box, local:transformState(localTransform(shape)) };
        }
        function geometryTree(shape) {
            return [persistent(shape), geometryState(shape), (shape.Kc || []).map(geometryTree)];
        }
        function sizeExpected() {
            return signature(deckSize());
        }
        function resizeState() {
            return { size:deckSize(), sizeType:native.yAc?.type ?? null, slides:native.Le.map(function (slide) {
                return slide.rg.Kc.map(geometryTree);
            }) };
        }
        function restoreSize(saved) {
            native.Dnh(saved.size[0], saved.size[1]);
            if (saved.sizeType !== null) native.yAc.LI(saved.sizeType);
            function restore(shape, entry) {
                if (!equal(transformState(localTransform(shape)), entry[1].local)) restoreTransform(shape, entry[1].local);
                (shape.Kc || []).forEach(function (child, index) { restore(child, entry[2][index]); });
            }
            native.Le.forEach(function (slide, index) {
                slide.rg.Kc.forEach(function (shape, shapeIndex) { restore(shape, saved.slides[index][shapeIndex]); });
            });
        }
        function fitSlideShapes() {
            var size = deckSize(), pageW = size[0] / 12700, pageH = size[1] / 12700, mm = 25.4 / 72;
            native.Le.forEach(function (slide) {
                slide.rg.Kc.forEach(function (shape) {
                    var box = geometry(shape), x = box.x, y = box.y, w = box.width, h = box.height;
                    if (![x, y, w, h].every(Number.isFinite)) fail('SLIDE_SIZE_UNMEASURABLE');
                    var angle = rotation(shape) * Math.PI / 180, c = Math.abs(Math.cos(angle)), s = Math.abs(Math.sin(angle));
                    var rotatedW = c * w + s * h, rotatedH = s * w + c * h;
                    var marginX = Math.max(0, (rotatedW - w) / 2), marginY = Math.max(0, (rotatedH - h) / 2);
                    var boundW = w + 2 * marginX, boundH = h + 2 * marginY;
                    if (x - marginX >= -1e-8 && y - marginY >= -1e-8
                            && x - marginX + boundW <= pageW + 1e-8 && y - marginY + boundH <= pageH + 1e-8) return;
                    // Leave one EMU for the converter's rounding of each independent coordinate.
                    var inset = 2 / 12700;
                    var ratio = Math.min(1, (pageW - 2 * inset) / boundW, (pageH - 2 * inset) / boundH);
                    var left = Math.min(Math.max(x + w / 2 - boundW * ratio / 2, inset), pageW - inset - boundW * ratio);
                    var top = Math.min(Math.max(y + h / 2 - boundH * ratio / 2, inset), pageH - inset - boundH * ratio);
                    var transform = localTransform(shape);
                    if (!transform) {
                        transform = inheritedTransform(shape).mb();
                        shape.la.EB(transform); transform.Yd(shape.la);
                    }
                    transform.Pj((left + marginX * ratio) * mm); transform.Qj((top + marginY * ratio) * mm);
                    transform.Po(w * ratio * mm); transform.mp(h * ratio * mm);
                });
            });
        }
        function slideExpected(slide) {
            return signature([String(slide.Ya), slide.rg.name, String(slide.Rs.Ya), slide.show !== false,
                transitionFields(slide), timingBinary(slide), slide.rg.qs && properties(slide.rg.qs), notesExpected(slide),
                slide.rg.Kc.map(function (shape) { return [String(shape.Ya), drawingBinary(withoutGeometry(shape))]; }),
                slide.b2.lW.map(function (comment) { return commentSemantic(comment.qb); })]);
        }
        function slideImages(slide) {
            var images = []; slide.kJ(images);
            var fill = slide.rg.qs?.JB?.vb?.fill;
            if (typeof fill?.qj === 'string') images.push(fill.qj);
            if (slide.Ry) slide.Ry.rg.Kc.forEach(function (shape) { if (shape.kJ) shape.kJ(images); });
            return images;
        }
        function textLineBounds(shape, units) {
            var matrix = shape.Yl, doc = shape.Yc && shape.Yc.content, lines = [];
            if (!matrix || !doc || !Array.isArray(doc.aa)) return null;
            for (var paragraph of doc.aa) {
                // The SDK lays out slide text in local millimetres. Each paragraph
                // page has its own origin, and dT includes the line's alignment.
                if (!paragraph.Jb || !paragraph.Ga || paragraph.Ga.length !== 1) return null;
                var page = paragraph.Ga[0];
                for (var line of paragraph.Jb) for (var range of line.De) {
                    if (![page.ka, line.ka, line.Kf.V0, line.Kf.cx, range.dT, range.W].every(Number.isFinite)) return null;
                    if (range.W <= 0) continue;
                    var left = range.dT, right = left + range.W;
                    var top = page.ka + line.ka - line.Kf.V0, bottom = page.ka + line.ka + line.Kf.cx;
                    var corners = [[left, top], [left, bottom], [right, top], [right, bottom]];
                    var x = corners.map(function (point) { return matrix.Sb(point[0], point[1]) * units; });
                    var y = corners.map(function (point) { return matrix.Rb(point[0], point[1]) * units; });
                    lines.push({ left:Math.min.apply(null, x), right:Math.max.apply(null, x),
                        top:Math.min.apply(null, y), bottom:Math.max.apply(null, y) });
                }
            }
            return lines.length ? lines : null;
        }
        function overlaps(a, b) {
            return Math.min(a.right, b.right) - Math.max(a.left, b.left) > 0.1
                && Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > 0.1;
        }
        function layoutCheck(slide, shapes) {
            var issues = [], unmeasured = [], bounds = [], tolerance = 0.75;
            var units = 72 / 25.4, pageWidth = native.YA() * units, pageHeight = native.xC() * units;
            shapes.forEach(function (item, index) {
                var shape = slide.rg.Kc[index], box = item.renderedBounds || item;
                // Placeholder shapes can inherit their bounds from the slide layout.
                if (![box.x, box.y, box.width, box.height].every(Number.isFinite) && [shape.x, shape.y, shape.ab, shape.bb].every(Number.isFinite)) {
                    box = { x:shape.x * units, y:shape.y * units, width:shape.ab * units, height:shape.bb * units };
                    item.renderedBounds = box;
                }
                if (![box.x, box.y, box.width, box.height].every(Number.isFinite)) {
                    unmeasured.push({ shapeId:item.id, check:'bounds' }); return;
                }
                var angle = item.rotation * Math.PI / 180;
                var w = Math.abs(Math.cos(angle)) * box.width + Math.abs(Math.sin(angle)) * box.height;
                var h = Math.abs(Math.sin(angle)) * box.width + Math.abs(Math.cos(angle)) * box.height;
                var left = box.x + (box.width - w) / 2, top = box.y + (box.height - h) / 2;
                var right = left + w, bottom = top + h;
                if (left < -tolerance || top < -tolerance || right > pageWidth + tolerance || bottom > pageHeight + tolerance) {
                    issues.push({ code:'OUT_OF_SLIDE', shapeId:item.id });
                }
                var stroke = item.style.lineWidth || 1;
                var entry = { id:item.id, left:left, top:top, right:right, bottom:bottom, cover:[], text:[] };
                bounds.push(entry);
                var fill = item.style.fillPaint, line = item.style.linePaint;
                var opaque = fill && fill.kind === 'solid' && !fill.modifiers.some(function (m) {
                    return m.name.startsWith('alpha') && m.value !== 100000;
                });
                var rectangular = !angle && item.shapeType === 'rect';
                if (!angle && (['table', 'chart'].includes(item.type) || rectangular && opaque)) entry.cover.push(entry);
                else if (!angle && line && line.kind === 'solid' && (w === 0 || h === 0 || rectangular)) {
                    // An outline only paints its edges. A horizontal or vertical rule is a degenerate outline.
                    if (h !== 0) [left, right].forEach(function (x) {
                        entry.cover.push({ left:x - stroke / 2, right:x + stroke / 2, top:top, bottom:bottom });
                    });
                    if (w !== 0) [top, bottom].forEach(function (y) {
                        entry.cover.push({ left:left, right:right, top:y - stroke / 2, bottom:y + stroke / 2 });
                    });
                } else if (opaque || fill && fill.kind === 'unsupported' || line && line.kind !== 'none'
                        || ['group', 'image', 'chart', 'table'].includes(item.type)) {
                    unmeasured.push({ shapeId:item.id, check:'occluder' });
                }
                if (['group', 'table', 'chart'].includes(item.type) || item.unsupported)
                    unmeasured.push({ shapeId:item.id, check:'text' });
                if (!item.text || !item.text.trim()) return;
                var body = shape.At && shape.At(), rect = shape.Fee && shape.Fee();
                if (!body || !rect || !Number.isFinite(shape.Via) || !Number.isFinite(shape.X_) || shape.Via <= 0
                        || shape.X_ <= 0 || body.wS || [AscFormat.GL, AscFormat.bP, AscFormat.N3].includes(body.wj)
                        || body.UB && shape.nZc && shape.nZc(body)) {
                    unmeasured.push({ shapeId:item.id, check:'text' }); return;
                }
                var inset = function (name, fallback) { return Number.isFinite(body[name]) ? body[name] : fallback; };
                var availableWidth = rect.r - rect.qe - inset('Pw', 2.54) - inset('mx', 2.54);
                var availableHeight = rect.b - rect.t - inset('ox', 1.27) - inset('Gx', 1.27);
                var horizontal = (shape.Via - availableWidth) * units > tolerance;
                var vertical = (shape.X_ - availableHeight) * units > tolerance;
                if (horizontal || vertical) issues.push({ code:'TEXT_OVERFLOW', shapeId:item.id, horizontal:horizontal, vertical:vertical });
                var lines = !angle && textLineBounds(shape, units);
                if (lines) { entry.text = lines; entry.cover = entry.cover.concat(lines); }
                else unmeasured.push({ shapeId:item.id, check:'textLineBounds' });
            });
            bounds.forEach(function (upper, index) {
                bounds.slice(0, index).forEach(function (lower) {
                    if (upper.cover.some(function (paint) { return lower.text.some(function (line) { return overlaps(paint, line); }); })) {
                        issues.push({ code:'TEXT_OCCLUDED', shapeId:upper.id, behindShapeId:lower.id });
                    }
                });
            });
            return { issues:issues, unmeasured:unmeasured, overlapBasis:'laid-out text lines against painted regions of higher objects in stacking order' };
        }
        function read(selectedSlide) {
            if (selectedSlide !== undefined && (!Number.isInteger(selectedSlide) || selectedSlide < 0 || selectedSlide >= native.Le.length)) fail('INVALID_SLIDE');
            var sectionSignature = sectionsExpected();
            return { full: selectedSlide === undefined, slideCount: native.Le.length, structureExpected: structureExpected(),
                sections:sectionsRead().map(function (section) {
                    return { sectionAction:'rename', sectionId:section.id, sectionName:section.name, expected:sectionSignature,
                        slideIds:section.slides.map(function (page) { return page.id; }) };
                }), sectionsExpected:sectionSignature,
                width: native.YA() * 72 / 25.4, height: native.xC() * 72 / 25.4, units: 'pt',
                size:{ width:deckSize()[0] / 12700, height:deckSize()[1] / 12700, expected:sizeExpected() },
                layouts:layouts().map(function (layout) {
                    return { id:String(layout.Ya), name:layout.rg.name, masterId:String(layout.ns.Ya), placeholders:layout.rg.Kc.map(placeholder).filter(Boolean) };
                }),
                themeColors:Object.assign(themeColors(), { available:availableSchemes() }),
                themeFonts:themeFonts(), masters:(native.QM || []).map(masterRead),
                slideOrder: native.Le.map(function (slide, index) {
                    var title = '';
                    for (var i = 0; i < slide.rg.Kc.length && !title; i++) {
                        var doc = content(slide.rg.Kc[i]);
                        if (doc && doc.GetElementsCount() && doc.GetElement(0).GetClassType() === 'paragraph') title = text(doc.GetElement(0));
                    }
                    return { id:String(slide.Ya), index:index, title:title, hidden:slide.show === false };
                }), slides: native.Le.map(function (slide, index) {
                if (selectedSlide !== undefined && selectedSlide !== index) return null;
                var shapes = drawings(slide.rg.Kc).map(function (shape) {
                    var siblings = shape.group ? shape.group.Kc : slide.rg.Kc, shapeIndex = siblings.indexOf(shape);
                    var result = Object.assign({ id:String(shape.Ya), index:shapeIndex, type:shapeKind(shape), name:persistent(shape).name,
                        shapeType:shape.la && shape.la.Ud && shape.la.Ud.AF || null, style:style(shape), expected:shapeExpected(shape) }, geometry(shape), orientation(shape));
                    result.hyperlink = shape.LHa()?.gfa?.id ? linkTarget(shape.LHa().gfa.id) : null;
                    if (result.type === 'chart') result.chart = chartRead(shape);
                    if (shape.group) result.groupId = String(shape.group.Ya);
                    if (shapeKind(shape) === 'group') result.memberIds = shape.Kc.map(function (child) { return String(child.Ya); });
                    if (['line', 'straightConnector1'].includes(result.shapeType)) Object.assign(result, lineEnds(shape));
                    if (placeholder(shape)) result.placeholder = placeholder(shape);
                    if (shapeKind(shape) === 'image') { result.imageHash = imageHash(shape); result.pixels = imagePixels(shape); }
                    if (shapeKind(shape) === 'table') {
                        if ([shape.x,shape.y,shape.ab,shape.bb].every(Number.isFinite)) result.renderedBounds = {
                            x:shape.x * 72 / 25.4, y:shape.y * 72 / 25.4, width:shape.ab * 72 / 25.4, height:shape.bb * 72 / 25.4 };
                        try { result.table = tableRead(shape); }
                        catch (error) {
                            if (error.message !== 'UNSUPPORTED_CONTENT') throw error;
                            result.unsupported = true; result.code = 'UNSUPPORTED_CONTENT';
                        }
                    }
                    if (!content(shape)) return result;
                    try {
                        var snapshot = state(shape);
                        return Object.assign(result, { text:snapshot.text, paragraphs:snapshot.paragraphs, textBox:textBox(shape) });
                    } catch (error) {
                        if (error.message !== 'UNSUPPORTED_CONTENT') throw error;
                        var doc = content(shape), elements = [];
                        for (var i = 0; i < doc.GetElementsCount(); i++) {
                            var element = doc.GetElement(i);
                            elements.push({ index:i, type:element.GetClassType(), text:element.GetClassType() === 'paragraph' ? text(element) : null });
                        }
                        return Object.assign(result, { unsupported:true, code:'UNSUPPORTED_CONTENT', elements:elements });
                    }
                });
                var animationsExpected = signature(timingBinary(slide));
                return { index:index, id:String(slide.Ya), expected:slideExpected(slide), notes:notesRead(slide),
                    layout:{ id:String(slide.Rs.Ya), name:slide.Rs.rg.name, masterId:String(slide.Rs.ns.Ya), expected:layoutExpected(slide) },
                    background:background(slide), hidden:slide.show === false, comments:slide.b2.lW.map(commentRead),
                    animations:animationDetails(slide).map(function (animation, index) {
                        var readOnly = { targets:animation.targets };
                        var unsupported = ['effect','trigger'].filter(function (key) { return !animation[key]; });
                        if (unsupported.length) readOnly.unsupported = unsupported;
                        return Object.assign({ slideId:String(slide.Ya), animationAction:'change', animationIndex:index,
                            expected:animationsExpected, readOnly:readOnly }, animationFields(animation));
                    }), animationsExpected:animationsExpected,
                    transition:transitionRead(transitionFields(slide)), shapes:shapes, layoutCheck:layoutCheck(slide, shapes.filter(function (shape) { return !shape.groupId; })) };
            }).filter(function (slide) { return slide !== null; }), fonts: Object.keys(AscFonts.Xxb).sort(),
                persistence: 'live-session', formatAdapter: 'OnlyOffice 7.0.1 build 37', untrustedContent: true };
        }
        function readOnly(selectedSlide) {
            // Native binary writers allocate temporary ID objects; observations must not broadcast them.
            var unregistered = AscCommon.Mg.XJ; AscCommon.History.pv(); AscCommon.Mg.XJ = true;
            try { return read(selectedSlide); }
            finally { AscCommon.Mg.XJ = unregistered; AscCommon.History.St(); }
        }
        function preview(value, limit) {
            var characters = Array.from(value);
            return characters.length <= limit ? value : characters.slice(0, limit).join('') + '…［已截断］';
        }
        function bodyText(doc) {
            var lines = [];
            for (var i = 0; doc && i < doc.GetElementsCount(); i++) {
                var paragraph = doc.GetElement(i);
                if (paragraph.GetClassType() !== 'paragraph') fail('UNSUPPORTED_CONTENT');
                lines.push(text(paragraph));
            }
            return lines.join(String.fromCharCode(10));
        }
        function objectText(shape) {
            if (shapeKind(shape) === 'table') return shape.Mc.aa.map(function (row) {
                return row.aa.map(function (cell) { return bodyText(content(cellBody(shape, cell))); }).join(String.fromCharCode(9));
            }).join(String.fromCharCode(10));
            return bodyText(content(shape));
        }
        function objectLabel(slide, shape) {
            var names = { shape:content(shape) ? '文本框' : '形状', table:'表格', image:'图片', chart:'图表', group:'组合', object:'对象' };
            return names[shapeKind(shape)] + ' ' + (slide.rg.Kc.indexOf(shape) + 1);
        }
        function pageLabel(index) { return '第 ' + (index + 1) + ' 页'; }
        function collaborationPageKey(slide) {
            try {
                return signature(slide.rg.Kc.map(function (shape) {
                    var bounds = geometry(shape);
                    return [persistent(shape), objectText(shape), Object.keys(bounds).map(function (key) {
                        return Number.isFinite(bounds[key]) ? Math.round(bounds[key] * 1000) : null;
                    })];
                }));
            } catch (error) {
                if (error.message !== 'UNSUPPORTED_CONTENT') throw error;
                return null;
            }
        }
        function collaborationAnchor(slide, shapes, kind) {
            return { type:'presentation', version:1, kind:kind, editorInstance:session, slideId:String(slide.Ya),
                pageKey:null, deckKey:null,
                objects:shapes.map(function (shape) { return { shapeId:String(shape.Ya), identity:persistent(shape) }; }) };
        }
        function uniquePageKey(slide, keys) {
            var key = keys.get(slide);
            return key && Array.from(keys.values()).filter(function (candidate) { return candidate === key; }).length === 1 ? key : null;
        }
        function pageKeys() {
            return new Map(native.Le.map(function (slide) { return [slide, collaborationPageKey(slide)]; }));
        }
        function stampCollaborationAnchor(anchor, slide, keys, deckKey) {
            anchor.pageKey = uniquePageKey(slide, keys);
            if (anchor.pageKey) anchor.deckKey = deckKey;
        }
        function resolveCollaborationAnchor(saved) {
            if (!saved || saved.type !== 'presentation' || saved.version !== 1 || !['objects','slide'].includes(saved.kind)
                    || typeof saved.editorInstance !== 'string' || typeof saved.slideId !== 'string' || !Array.isArray(saved.objects)
                    || (saved.kind === 'objects' ? !saved.objects.length : saved.objects.length)) fail('ANCHOR_EXPIRED');
            var sameSession = saved.editorInstance === session;
            var keys = sameSession ? null : pageKeys();
            // Without a persistent slide ID, provenance is limited to the same
            // observable deck. An old page fingerprint alone could match a replacement.
            if (!sameSession && (typeof saved.pageKey !== 'string'
                    || signature(Array.from(keys.values())) !== saved.deckKey)) fail('ANCHOR_EXPIRED');
            var slides = native.Le.filter(function (slide) {
                return sameSession ? String(slide.Ya) === saved.slideId
                    : keys.get(slide) === saved.pageKey;
            });
            if (slides.length !== 1) fail('ANCHOR_EXPIRED');
            var slide = slides[0], shapes = saved.objects.map(function (object) {
                if (!object || typeof object.shapeId !== 'string' || !object.identity) fail('ANCHOR_EXPIRED');
                var matches = slide.rg.Kc.filter(function (shape) {
                    return (!sameSession || String(shape.Ya) === object.shapeId) && equal(persistent(shape), object.identity);
                });
                if (matches.length !== 1) fail('ANCHOR_EXPIRED');
                return matches[0];
            });
            if (new Set(shapes).size !== shapes.length) fail('ANCHOR_EXPIRED');
            return { slide:slide, shapes:shapes };
        }
        // asc_GetSelectedText() reads only the CURRENT paragraph and returns null once the
        // selection spans paragraphs; read the selected range from the text controller
        // instead, joining per-paragraph fragments the way objectText joins whole paragraphs.
        function selectedRangeText(controller) {
            try {
                var target = controller.vj();
                if (!target || typeof target.tn !== 'function') return '';
                var whole = target.tn(false);
                if (typeof whole !== 'string' || !whole) return '';
                if (!Array.isArray(target.aa) || !target.Selection) return whole;
                var ranged = target.Selection.Ha ? target.Selection : null;
                var from = ranged ? Math.min(ranged.ta, ranged.sa) : target.oa.Ka;
                var to = ranged ? Math.max(ranged.ta, ranged.sa) : target.oa.Ka;
                var parts = [];
                for (var i = from; i <= to && i < target.aa.length; i++) {
                    var fragment = target.aa[i].tn(false);
                    if (fragment) parts.push(fragment);
                }
                return parts.length ? parts.join(String.fromCharCode(10)) : '';
            } catch (error) {
                return '';
            }
        }
        function selection() {
            var slide = native.Le[native.jc];
            if (!slide) fail('NO_SELECTION');
            var controller = native.qC();
            if (!controller) fail('NO_SELECTION');
            var active = controller.selection;
            if (active.Zc || active.og || active.DL || active.gra) fail('UNSUPPORTED_SELECTION');
            var selectedText = active.Ae ? (Api.asc_GetSelectedText() || selectedRangeText(controller)) : '';
            if (active.Ae && !selectedText) fail('NO_SELECTION');
            if (!controller.dd.length) fail('NO_SELECTION');
            if (native.PY || controller.dd.some(function (shape) { return !slide.rg.Kc.includes(shape); })) fail('UNSUPPORTED_SELECTION');
            var shapes = slide.rg.Kc.filter(function (shape) { return controller.dd.includes(shape); });
            var labels = shapes.map(function (shape) { return objectLabel(slide, shape); });
            var parts;
            try { parts = shapes.map(function (shape) { return objectText(shape) || '［' + objectLabel(slide, shape) + '］'; }); }
            catch (error) { if (error.message !== 'UNSUPPORTED_CONTENT') throw error; fail('UNSUPPORTED_SELECTION'); }
            var anchor = collaborationAnchor(slide, shapes, 'objects');
            if (selectedText) anchor.text = selectedText;
            // A duplicate at capture time must not become a valid fallback if one copy is later deleted.
            var keys = pageKeys();
            stampCollaborationAnchor(anchor, slide, keys, signature(Array.from(keys.values())));
            return { label:pageLabel(native.jc) + ' · ' + (labels.length === 1 ? labels[0] : labels.length + ' 个对象'),
                preview:preview(selectedText || parts.join(String.fromCharCode(10)), 480), anchor:anchor };
        }
        function locateCollaborationAnchor(saved) {
            var resolved = resolveCollaborationAnchor(saved), index = native.Le.indexOf(resolved.slide);
            native.Axh();
            Api.goToPage(index);
            if (native.jc !== index) fail('ANCHOR_EXPIRED');
            var controller = resolved.slide.An;
            controller.Xh();
            // The slide controller paints objects on its local drawing page (0).
            resolved.shapes.forEach(function (shape) { controller.yj(shape, 0); });
            native.Nz(); native.Gk(); native.mf(); controller.vp();
            return { located:true };
        }
        // Whole-text coordinates match objectText: paragraph texts joined with '\n'.
        // Reports the covered character span, the surrounding paragraph, and the whole text.
        function formatCoverage(op, shape, whole) {
            var doc = content(shape);
            if (!op.textRange && op.paragraph === undefined)
                return { whole:[0, whole.length], paragraph:[0, whole.length], span:[0, whole.length] };
            var located = op.textRange
                ? locateTextRange(op, doc.GetElementsCount(), function (index) { return text(doc.GetElement(index)); })
                : { index: op.paragraph };
            if (!Number.isInteger(located.index) || located.index < 0 || located.index >= doc.GetElementsCount()) fail('INVALID_PARAGRAPH');
            var offset = 0;
            for (var i = 0; i < located.index; i++) offset += text(doc.GetElement(i)).length + 1;
            var length = text(doc.GetElement(located.index)).length;
            var range = located.range || [0, length];
            return { whole:[0, whole.length], paragraph:[offset, offset + length], span:[offset + range[0], offset + range[1]] };
        }
        function assertScope(saved, ops, locked) {
            if (!Array.isArray(saved) || !saved.length) fail('INVALID_SCOPE');
            var allowed = new Map();
            saved.forEach(function (entry) {
                if (!entry || entry.kind !== 'objects') fail('SCOPE_VIOLATION');
                try {
                    resolveCollaborationAnchor(entry).shapes.forEach(function (shape) { allowed.set(shape, entry.text); });
                } catch (error) { if (error.message !== 'ANCHOR_EXPIRED') throw error; fail('SCOPE_TARGET_EXPIRED'); }
            });
            ops.forEach(function (op, index) {
                if (!op || !['set_shape_text','set_shape_text_format','set_shape_geometry','set_shape_style',
                    'set_shape_rotation','replace_slide_image'].concat(tableOps).includes(op.op)) fail('SCOPE_VIOLATION');
                var target;
                try { target = anchor(op); }
                catch (error) { fail('SCOPE_VIOLATION'); }
                if (!allowed.has(target.shape) || locked && (!locked[index]
                    || locked[index].slide !== target.slide || locked[index].shape !== target.shape)) fail('SCOPE_VIOLATION');
                var selected = allowed.get(target.shape);
                if (!selected) return;
                var before = objectText(target.shape);
                var start = before.indexOf(selected), end = start + selected.length;
                // Repeated or changed text cannot prove which characters the user selected.
                if (start < 0 || before.lastIndexOf(selected) !== start) fail('SCOPE_TARGET_EXPIRED');
                if (op.op === 'set_shape_text_format') {
                    // Format ops cover a character span: textRange inside one paragraph, a whole
                    // paragraph, or the whole text. Paragraph-level fields (spacing, indent,
                    // alignment, list) restyle their paragraph; textBox the whole shape.
                    if (op.text !== undefined) fail('SCOPE_VIOLATION');
                    var coverage = formatCoverage(op, target.shape, before);
                    var span = op.textBox !== undefined ? coverage.whole
                        : paragraphFields.concat(['alignment', 'list']).some(function (key) { return op[key] !== undefined; }) ? coverage.paragraph
                        : coverage.span;
                    if (span[0] < start || span[1] > end) fail('SCOPE_VIOLATION');
                    return;
                }
                if (op.op !== 'set_shape_text' || typeof op.text !== 'string'
                        || op.text.length < before.length - selected.length
                        || !op.text.startsWith(before.slice(0, start)) || !op.text.endsWith(before.slice(end))
                        || runFields.concat(paragraphFields, ['alignment', 'list', 'textRange']).some(function (key) { return op[key] !== undefined; }))
                    fail('SCOPE_VIOLATION');
                // set_shape_text rewrites the changed paragraph's runs. Allow it only
                // when those runs are wholly inside the selection.
                if (selected !== before) fail('SCOPE_UNSUPPORTED_TARGET');
            });
        }
        function shortValue(value) { return value == null ? '默认' : value === 'none' ? '无' : String(value); }
        function formatSummary(snapshot) {
            return snapshot.paragraphs.map(function (paragraph) {
                var runs = paragraph.runs.map(function (run) {
                    var fmt = run.format;
                    return [fmt.font, fmt.fontEastAsia, fmt.fontComplexScript, fmt.size == null ? null : fmt.size + ' 磅',
                        fmt.color, fmt.bold ? '粗体' : null, fmt.italic ? '斜体' : null].filter(Boolean).join(' ');
                });
                return [paragraph.alignment, paragraph.list !== 'none' ? '列表：' + paragraph.list : null,
                    Array.from(new Set(runs)).filter(Boolean).join(' / ')].filter(Boolean).join('，') || '默认格式';
            }).join('；');
        }
        function describeObject(shape) {
            try { return objectText(shape) || '［无文本］'; }
            catch (error) { if (error.message !== 'UNSUPPORTED_CONTENT') throw error; return '［对象含不支持预览的内容］'; }
        }
        function describePage(slide) {
            return slide.rg.Kc.map(describeObject).join(String.fromCharCode(10)) || '［空白页］';
        }
        function fieldSummary(target, keys) {
            var titles = { fill:'填充', lineColor:'描边颜色', lineWidth:'描边宽度', lineDash:'线型', lineTransparency:'描边透明度',
                startArrow:'起点箭头', endArrow:'终点箭头', startArrowSize:'起点箭头大小', endArrowSize:'终点箭头大小',
                shadow:'外阴影', background:'背景', image:'图片', rotation:'旋转', flipH:'水平翻转', flipV:'垂直翻转' };
            var values = target.shape ? style(target.shape) : { fillPaint:background(target.slide).fillPaint };
            function paintText(paint) {
                if (!paint) return '默认';
                if (paint.kind === 'solid') {
                    var alpha = paint.modifiers.find(function (mod) { return mod.name === 'alpha'; });
                    return paint.base + (alpha ? '（透明度 ' + (100 - alpha.value / 1000) + '%）' : '');
                }
                if (paint.stops) return (paint.kind === 'linear' ? '线性渐变 ' + paint.angle + '°' : '径向渐变')
                    + ' ' + paint.stops.map(function (stop) { return paintText(stop.paint); }).join(' → ');
                return { none:'无', picture:'图片', pattern:'图案 ' + paint.pattern, unsupported:'其他填充' }[paint.kind];
            }
            return keys.map(function (key) {
                var value = values[key];
                if (key === 'rotation') value = Math.round(rotation(target.shape) * 1000) / 1000 + '°';
                else if (key === 'flipH' || key === 'flipV') value = orientation(target.shape)[key] ? '是' : '否';
                else if (key === 'image') value = '校验值 ' + imageHash(target.shape);
                else if (key === 'fill' || key === 'background') value = paintText(values.fillPaint);
                else if (key === 'lineColor' || key === 'lineTransparency') value = paintText(values.linePaint);
                else if (key === 'shadow') value = value ? paintText(value.paint) + ' 距离 ' + value.distance + ' 磅' : '无';
                else if (key.endsWith('ArrowSize') && value) value = value.width + ' × ' + value.length;
                return titles[key] + '：' + shortValue(value);
            }).join('；');
        }
        function changeSummary(change, target, observed) {
            var slide = target.slide, shape = target.shape, kind = change.kind;
            var suffix = '', before, after;
            if (observed.linkChange) {
                before = observed.linkChange[0]; after = observed.linkChange[1]; suffix = '超链接';
            } else if (kind === 'presentation-chart') {
                before = observed.chartChange[0]; after = observed.chartChange[1]; suffix = '图表';
            } else if (kind === 'presentation-text' && change.before.text !== change.after.text) {
                before = change.before.text; after = change.after.text; suffix = '文本';
            } else if (kind === 'presentation-text') {
                before = formatSummary(change.before); after = formatSummary(change.after); suffix = '文字格式';
                if (before === after) after += '［直接格式属性已更新］';
            } else if (kind === 'presentation-geometry') {
                var names = { x:'横向', y:'纵向', width:'宽', height:'高' };
                var measure = function (bounds) { return change.keys.map(function (key) {
                    return names[key] + ' ' + Math.round(bounds[key] * 1000) / 1000 + ' 磅';
                }).join('，'); };
                before = measure(change.before); after = measure(change.after); suffix = '位置和尺寸';
            } else if (kind === 'presentation-table-grid') {
                before = change.before; after = change.after; suffix = change.label;
            } else if (kind === 'presentation-style' || kind === 'presentation-background') {
                var keys = observed.styleKeys;
                before = observed.fields; after = fieldSummary(target, keys);
                if (before === after) after += '［格式属性已更新］';
                suffix = shape ? '外观' : '背景';
            } else if (kind === 'presentation-animation') {
                before = observed.animation[0]; after = observed.animation[1]; suffix = '对象动画';
            } else if (kind === 'presentation-sections') {
                var sections = function (items) { return items.map(function (item) { return item.name + '（' + item.slides.length + ' 页）'; }).join('、'); };
                before = sections(change.before) || '［无节］'; after = sections(change.after) || '［无节］'; suffix = '节';
            } else if (kind === 'presentation-visibility') {
                before = change.before ? '可见' : '隐藏'; after = change.after ? '可见' : '隐藏'; suffix = '放映可见性';
            } else if (kind === 'presentation-comment') {
                shape = null;
                var summary = function (entry) {
                    return entry ? [entry.data.h0].concat(entry.data.WJ.map(function (reply) { return reply.h0; })).join(' / ')
                        + (entry.data.o4 ? '［已解决］' : '') : '［无批注］';
                };
                before = summary(change.before); after = summary(change.after); suffix = '批注';
            } else if (kind === 'presentation-transition') {
                before = transitionText(change.before); after = transitionText(change.after); suffix = '切换效果';
            } else if (kind === 'presentation-notes') {
                shape = null;
                before = change.before; after = change.after; suffix = '讲者备注';
            } else if (kind === 'presentation-layout') {
                before = change.before; after = change.after; suffix = '版式';
            } else if (kind === 'presentation-size') {
                var measureSize = function (size) { return size.map(function (value) { return value / 12700; }).join(' × ') + ' 磅'; };
                before = measureSize(change.before); after = measureSize(change.after); suffix = '幻灯片尺寸';
            } else if (kind === 'presentation-theme-colors') {
                before = observed.schemeNames.join('、'); after = observed.scheme; suffix = '主题配色';
            } else if (kind === 'presentation-group') {
                shape = null;
                var count = change.count + ' 个对象';
                before = change.grouped ? count : '组合（' + count + '）';
                after = change.grouped ? '组合（' + count + '）' : count;
                suffix = change.grouped ? '组合对象' : '取消组合';
            } else if (kind === 'presentation-reorder-shape') {
                before = '叠放位置 ' + (change.fromIndex + 1); after = '叠放位置 ' + (slide.rg.Kc.indexOf(shape) + 1); suffix = '叠放顺序';
            } else if (kind === 'presentation-move-slide') {
                before = pageLabel(change.fromIndex); after = pageLabel(native.Le.indexOf(slide)); suffix = '页序';
            } else if (kind === 'presentation-delete-slide' || kind === 'presentation-delete-shape') {
                before = observed.removed; after = '［已删除］'; suffix = '删除';
            } else if (kind === 'presentation-insert-shape') {
                shape = slide.rg.Kc.find(function (item) { return String(item.Ya) === change.shapeId; });
                before = '［不存在］'; after = describeObject(shape); suffix = '新增';
            } else if (kind === 'presentation-insert-slide' || kind === 'presentation-duplicate-slide') {
                slide = native.Le.find(function (item) { return String(item.Ya) === change.slideId; });
                before = '［不存在］'; after = describePage(slide); suffix = '新增页面';
            } else return null;
            var index = native.Le.indexOf(slide), deleted = suffix === '删除';
            var deckChange = ['presentation-size','presentation-theme-colors','presentation-sections'].includes(kind);
            return { slide:slide, shape:shape, deleted:deleted, group:deckChange ? '整份演示文稿' : pageLabel(index < 0 ? change.index : index),
                label:[shape ? observed.removedLabel || objectLabel(slide, shape) : null, suffix].filter(Boolean).join(' · '),
                before:preview(before, 240), after:preview(after, 240) };
        }
        function finishChanges(changes) {
            if (!changes.length) return [];
            var keys = pageKeys(), deckKey = signature(Array.from(keys.values()));
            return changes.map(function (change) {
                var removed = change.deleted || !keys.has(change.slide) || change.shape && !change.slide.rg.Kc.includes(change.shape);
                var anchor = collaborationAnchor(change.slide, change.shape ? [change.shape] : [],
                    (removed ? 'deleted-' : '') + (change.shape ? 'objects' : 'slide'));
                if (!removed) stampCollaborationAnchor(anchor, change.slide, keys, deckKey);
                return { group:change.group, label:change.label, anchor:anchor, before:change.before, after:change.after };
            });
        }
        function anchor(op) {
            if (op.op === 'set_slide_animation') {
                var slide = native.Le.find(function (item) { return String(item.Ya) === op.slideId; });
                if (!slide) fail('CONFLICT');
                var shape = op.shapeId && drawings(slide.rg.Kc).find(function (item) { return String(item.Ya) === op.shapeId; });
                if (op.shapeId && !shape) fail('CONFLICT');
                return { slide:slide, lock:slide.RWa, shape:shape };
            }
            if (op.op === 'set_slide_section') return { slide:native.Le[0], lock:native.H1e };
            if (slideCommentOps.includes(op.op)) {
                var slide = native.Le.find(function (item) { return String(item.Ya) === op.slideId; });
                if (!slide) fail('CONFLICT');
                if (op.op === 'add_slide_comment') {
                    var shape = op.shapeId && drawings(slide.rg.Kc).find(function (item) { return String(item.Ya) === op.shapeId; });
                    if (op.shapeId && !shape) fail('CONFLICT');
                    return { slide:slide, shape:shape };
                }
                var comment = slide.b2.lW.find(function (item) { return String(item.Ya) === op.commentId; });
                if (!comment) fail('CONFLICT');
                return { slide:slide, comment:comment };
            }
            if (op.op === 'set_theme_fonts') return { slide:native.Le[0], lock:native.H1e };
            if (masterOps.includes(op.op)) {
                var master = native.QM.find(function (item) { return String(item.Ya) === op.masterId; });
                if (!master) fail('CONFLICT');
                var masterShape = master.rg.Kc.find(function (item) { return String(item.Ya) === op.shapeId; });
                if (op.shapeId && (!masterShape || !masterObject(masterShape))) fail('CONFLICT');
                return { slide:native.Le.find(function (slide) { return slide.Rs.ns === master; }) || native.Le[0],
                    lock:native.H1e, master:master, masterShape:masterShape };
            }
            if (op.op === 'set_slide_size' || op.op === 'set_theme_colors')
                return { slide:native.Le[0], lock:op.op === 'set_slide_size' ? native.i1e : native.H1e };
            if (['delete_slide', 'move_slide', 'duplicate_slide', 'insert_text_box', 'insert_shape', 'insert_slide_image', 'insert_slide_table', 'insert_slide_chart', 'set_slide_background', 'set_slide_transition', 'set_slide_notes', 'set_slide_layout', 'group_shapes','set_slide_hidden'].includes(op.op)) {
                var selected = native.Le.find(function (slide) { return String(slide.Ya) === op.slideId; });
                if (!selected) fail('CONFLICT');
                if (op.op === 'set_slide_notes' && noteShape(selected))
                    return { slide:selected, shape:noteShape(selected), notes:selected.Ry };
                var locks = { set_slide_background:selected.H7a, set_slide_transition:selected.RWa, set_slide_layout:selected.m8a, set_slide_hidden:selected.Cnb };
                if (op.op === 'group_shapes') {
                    var members = selected.rg.Kc.filter(function (shape) { return op.shapeIds.includes(String(shape.Ya)); });
                    if (members.length < 2 || members.length !== op.shapeIds.length || members.some(function (shape) { return !shape.bba(); }))
                        fail('CANNOT_GROUP_SHAPES');
                    return { slide:selected, members:members };
                }
                return { slide:selected, lock:locks[op.op], anchorSlide:op.op === 'move_slide' };
            }
            if (op.op === 'insert_slide') {
                var after = native.Le.find(function (slide) { return String(slide.Ya) === op.afterSlideId; });
                if (!after) fail('CONFLICT');
                return { slide:after, anchorSlide:true };
            }
            if (!Number.isInteger(op.slide) || op.slide < 0) fail('INVALID_SLIDE');
            if (typeof op.shapeId !== 'string') fail('INVALID_SHAPE');
            var slide = native.Le[op.slide];
            var shape = slide && drawings(slide.rg.Kc).find(function (item) { return String(item.Ya) === op.shapeId; });
            if (!shape) fail('CONFLICT');
            if (tableOps.includes(op.op) && shapeKind(shape) !== 'table') fail('TARGET_NOT_TABLE');
            if (['set_shape_text', 'set_shape_text_format'].includes(op.op) && !content(shape)) fail('TARGET_NOT_TEXT_SHAPE');
            if (op.op === 'ungroup_shapes' && (shapeKind(shape) !== 'group' || shape.group || !shape.oDa())) fail('CANNOT_UNGROUP_SHAPES');
            // The SDK edits members in group coordinates. Top-level structural operations use slide order.
            if (shape.group && ['delete_shape','duplicate_shape','reorder_shape'].includes(op.op)) fail('GROUP_MEMBER_STRUCTURE');
            return { slide: slide, shape: shape };
        }
        function expectedTarget(op, target) {
            if (target.comment) return ['comment', target.comment, function () { return signature(commentSemantic(target.comment.qb)); }];
            switch (op.op) {
                case 'set_slide_animation': return ['animations', target.slide, function () { return signature(timingBinary(target.slide)); }];
                case 'set_slide_section': return ['sections', native, function () { return sectionsExpected(); }];
                case 'insert_slide': case 'move_slide': return ['structure', native, structureExpected];
                case 'set_slide_size': return ['size', native, sizeExpected];
                case 'set_theme_colors': return ['theme-colors', native, function () { return themeColors().expected; }];
                case 'set_theme_fonts': return ['theme-fonts', native, function () { return themeFonts().expected; }];
                case 'set_slide_notes': return ['notes', target.slide, function () { return notesExpected(target.slide); }];
                case 'set_slide_layout': return ['layout', target.slide, function () { return layoutExpected(target.slide); }];
            }
            if (target.master) return ['master', target.master, function () { return masterSignature(target.master); }];
            if (tableOps.includes(op.op) || op.op === 'set_slide_hyperlink' && op.tableRange) return ['table', target.shape, function () { return tableExpected(target.shape); }];
            if (target.shape && op.op !== 'add_slide_comment') return ['shape', target.shape, function () { return shapeExpected(target.shape); }];
            return ['slide', target.slide, function () { return slideExpected(target.slide); }];
        }
        function targetPresent(target) {
            if (target.expectedOwner === native && !target.anchorSlide) return true;
            if (target.master) return native.QM.includes(target.master)
                && (!target.masterShape || target.master.rg.Kc.includes(target.masterShape));
            if (!native.Le.includes(target.slide)) return false;
            if (target.notes) return noteShape(target.slide) === target.shape;
            if (target.comment && !target.slide.b2.lW.includes(target.comment)) return false;
            if (!target.shape && !target.members) return true;
            var objects = drawings(target.slide.rg.Kc);
            return (!target.shape || objects.includes(target.shape))
                && (!target.members || target.members.every(function (shape) { return target.slide.rg.Kc.includes(shape); }));
        }
        function acquired(targets, callback) {
            var collaboration = AscCommon.Gd, pending = [], seen = {};
            //DBG-TEMP gate markers, remove after diagnosis
            if (!native.vL() || collaboration.Wra() || !Api.pl.qM || !Api.pl.lm)
                fail('CONFLICT_OR_BUSY\nDBG1 entry vL=' + native.vL() + ' wr=' + collaboration.Wra() + ' qM=' + !!Api.pl.qM + ' lm=' + !!Api.pl.lm);
            targets = targets.map(function (target) {
                var shape = target.shape;
                while (shape?.group) shape = shape.group;
                return Object.assign({}, target, { shape:shape });
            });
            targets.forEach(function (target) {
                var shape = target.shape, slide = target.slide, object = target.lock || target.comment || shape || slide.Yna;
                if (seen[object.Ya]) return;
                seen[object.Ya] = true;
                if (![AscCommon.Rva, AscCommon.Gba].includes(slide.Yna.cg.ea)
                        || ![AscCommon.Rva, AscCommon.Gba].includes(object.cg.ea))
                    fail('CONFLICT_OR_BUSY\nDBG2 lockstate slide=' + slide.Yna.cg.ea + ' obj=' + object.cg.ea);
                var held = Api.pl.lm.pM[object.Ya];
                if (held && held.state === 2) return;
                if (held && held.state !== 0)
                    fail('CONFLICT_OR_BUSY\nDBG3 held ya=' + object.Ya + ' state=' + held.state);
                // Type 2 is the SDK's slide deletion lock; it also protects the insertion anchor.
                pending.push({ object:object, block:(target.comment || shape) && !target.lock
                    ? { type:1, slideId:target.notes ? target.notes.Ib() : slide.Yna.Ib(), objId:object.Ib(), guid:object.Ib() }
                    : { type:2, val:object.Ib(), guid:object.Ib() } });
            });
            var index = 0;
            function finish(error) {
                if (error) { response.error = error; send(); return; }
                function settled() {
                    return !collaboration.Wra() && native.vL() && !targets.some(function (target) {
                        var held = Api.pl.lm.pM[(target.lock || target.comment || target.shape || target.slide.Yna).Ya];
                        return !held || held.state !== 2 || ![AscCommon.Rva, AscCommon.Gba].includes(target.slide.Yna.cg.ea);
                    });
                }
                function proceed() {
                    try { callback(); } catch (error) { response.error = String(error.message || error); }
                    // The bridge uses interface=true; font loading and repaint finish here.
                    Api.fUc(send);
                }
                // The SDK applies granted locks to its local table on its collaboration tick; with
                // another editor online that tick lags behind the m4b grant callbacks. Wait for it,
                // then trust the server grants every callback already verified over the stale table.
                var attempts = 0;
                (function settle() {
                    if (settled()) { proceed(); return; }
                    if (attempts++ >= 10) {
                        if (native.vL() && pending.every(function (item) { return item.granted; })) { proceed(); return; }
                        response.error = 'CONFLICT_OR_BUSY\nDBG4 finish unsettled wr=' + collaboration.Wra()
                            + ' vL=' + native.vL();
                        send(); return;
                    }
                    window.setTimeout(settle, 300);
                })();
            }
            function next() {
                if (index === pending.length) { finish(); return; }
                var item = pending[index++];
                // r0b/Ekd are optimistic and can globally undo on refusal; use our own callback.
                Api.pl.m4b([item.block], function (result) {
                    if (!result || !result.lock || result.error) { finish('CONFLICT_OR_BUSY\nDBG5 m4b refused ' + JSON.stringify(result)); return; }
                    item.granted = true;
                    item.object.cg.gJ(AscCommon.Gba, false);
                    collaboration.ilb(item.object);
                    next();
                });
            }
            window.setTimeout(function () {
                try { next(); } catch (error) { finish(String(error.message || error)); }
            }, 0);
        }
        function validate(op) {
            if (op.op === 'set_theme_fonts' || masterOps.includes(op.op)) {
                if (op.op === 'set_theme_fonts' && !Object.keys(themeFontFields).some(function (key) { return op[key] !== undefined; })) fail('EMPTY_MASTER_CHANGE');
                if (op.op === 'set_master_text_style' && !['size','bold','color'].some(function (key) { return op[key] !== undefined; })) fail('EMPTY_MASTER_CHANGE');
                return;
            }
            if (op.op === 'set_slide_section') {
                var add = op.sectionAction === 'add', rename = op.sectionAction === 'rename', move = op.sectionAction === 'move';
                if (add === !!op.sectionId || (add || rename) !== !!op.sectionName || move && !op.slideIds?.length
                        || !add && !rename && !move && op.slideIds) fail('INVALID_SECTION_CHANGE');
                return;
            }
            if (op.op === 'set_slide_animation') {
                var add = op.animationAction === 'add', move = op.animationAction === 'move', remove = op.animationAction === 'remove';
                if (add ? !op.shapeId || !op.animationEffect || op.animationIndex !== undefined
                        : op.animationIndex === undefined || move && op.toIndex === undefined
                        || (move || remove) && animationFieldNames.some(function (key) { return key in op; }))
                    fail('INVALID_ANIMATION_CHANGE');
                return;
            }
            if (tableOps.includes(op.op) || slideCommentOps.includes(op.op) || op.op === 'set_slide_hidden') return;
            if (['set_slide_notes', 'set_slide_layout', 'set_slide_size', 'set_theme_colors',
                'delete_slide', 'delete_shape', 'duplicate_slide', 'group_shapes', 'ungroup_shapes'].includes(op.op)) return;
            if (op.op === 'insert_slide') return;
            if (op.op === 'reorder_shape') {
                if (!Number.isInteger(op.toIndex) || op.toIndex < 0) fail('INVALID_SHAPE_INDEX');
                return;
            }
            if (op.op === 'set_shape_rotation') {
                if (!Object.keys(orientationFields).some(function (key) { return op[key] !== undefined; })) fail('INVALID_ROTATION');
                return;
            }
            if (op.op === 'duplicate_shape') {
                ['x', 'y'].forEach(function (key) { if (op[key] !== undefined && !Number.isFinite(op[key])) fail('INVALID_GEOMETRY'); });
                return;
            }
            if (op.op === 'replace_slide_image') {
                if (typeof op.dataUrl !== 'string' || !new RegExp('^data:image/(png|jpeg);base64,[A-Za-z0-9+/]+={0,2}$').test(op.dataUrl)) fail('INVALID_IMAGE');
                return;
            }
            if (['set_slide_chart','set_slide_hyperlink'].includes(op.op)) return;
            if (op.op === 'set_slide_transition') {
                if (!['effect', 'variant', 'duration', 'advanceOnClick', 'autoAdvance', 'advanceAfter'].some(function (key) { return op[key] != null; })) fail('INVALID_TRANSITION');
                if (op.effect !== undefined && !transitionEffects.hasOwnProperty(op.effect)) fail('INVALID_TRANSITION');
                if (op.variant != null && typeof op.variant !== 'string') fail('INVALID_TRANSITION_VARIANT');
                if (op.duration != null && (!Number.isFinite(op.duration) || op.duration <= 0 || op.duration > 60)) fail('INVALID_TRANSITION_DURATION');
                if ([op.advanceOnClick, op.autoAdvance].some(function (value) { return value !== undefined && typeof value !== 'boolean'; })) fail('INVALID_TRANSITION');
                if (op.advanceAfter != null && (!Number.isFinite(op.advanceAfter) || op.advanceAfter < 0 || op.advanceAfter > 86399)) fail('INVALID_TRANSITION');
                return;
            }
            if (op.op === 'move_slide') {
                if (!Number.isInteger(op.toIndex) || op.toIndex < 0 || op.toIndex >= native.Le.length) fail('INVALID_SLIDE_INDEX');
                return;
            }
            if (['set_shape_style', 'set_slide_background'].includes(op.op)) return;
            if (op.op === 'insert_shape') {
                ['fill', 'lineColor'].forEach(function (key) {
                    if (op[key] !== undefined && op[key] !== 'none' && (typeof op[key] !== 'string' || !/^#[0-9a-f]{6}$/i.test(op[key]))) fail('INVALID_COLOR');
                });
                if (op.lineWidth !== undefined && (!Number.isFinite(op.lineWidth) || op.lineWidth < 0)) fail('INVALID_LINE_WIDTH');
                if (op.shapeType === 'line') {
                    var points = ['startX','startY','endX','endY'];
                    if (!points.every(function (key) { return Number.isFinite(op[key]); })
                            || Math.round(op.startX * 12700) === Math.round(op.endX * 12700)
                            && Math.round(op.startY * 12700) === Math.round(op.endY * 12700)
                            || ['x','y','width','height','fill','text','font','size','color','bold'].some(function (key) { return op[key] !== undefined; })) fail('INVALID_LINE_POINTS');
                    return;
                }
                if (['startX','startY','endX','endY','startArrow','endArrow'].some(function (key) { return op[key] !== undefined; })) fail('INVALID_LINE_POINTS');
            }
            if (['insert_text_box', 'insert_shape', 'insert_slide_image', 'insert_slide_table', 'insert_slide_chart'].includes(op.op)) {
                ['x', 'y', 'width', 'height'].forEach(function (key) {
                    if (!Number.isFinite(op[key]) || (key === 'width' || key === 'height') && op[key] <= 0) fail('INVALID_GEOMETRY');
                });
                if (op.op === 'insert_slide_chart') {
                    if (!['column', 'line', 'pie'].includes(op.chartType) || !Array.isArray(op.categories)
                            || !op.categories.length || op.categories.length > 50
                            || op.categories.some(function (label) { return typeof label !== 'string' || !label.trim() || label.length > 100; })
                            || !Array.isArray(op.series) || !op.series.length || op.series.length > 8
                            || op.chartType === 'pie' && op.series.length !== 1
                            || op.series.some(function (series) {
                                return !series || typeof series.name !== 'string' || !series.name.trim() || series.name.length > 100
                                    || !Array.isArray(series.values) || series.values.length !== op.categories.length
                                    || series.values.some(function (value) { return !Number.isFinite(value) || op.chartType === 'pie' && value < 0; });
                            })) fail('INVALID_CHART_DATA');
                    return;
                }
                if (op.op === 'insert_slide_table') {
                    if (!Array.isArray(op.values) || !op.values.length || !Array.isArray(op.values[0]) || !op.values[0].length
                            || op.values.length * op.values[0].length > 400 || op.values.some(function (row) {
                                return !Array.isArray(row) || row.length !== op.values[0].length || row.some(function (cell) { return typeof cell !== 'string'; });
                            })) fail('INVALID_TABLE_VALUES');
                    return;
                }
                if (op.op === 'insert_slide_image') {
                    if (typeof op.dataUrl !== 'string' || !new RegExp('^data:image/(png|jpeg);base64,[A-Za-z0-9+/]+={0,2}$').test(op.dataUrl)) fail('INVALID_IMAGE');
                    return;
                }
                if (op.op === 'insert_shape' && op.text === undefined) return;
                if (typeof op.text !== 'string') fail('INVALID_TEXT');
            }
            if (op.op === 'set_shape_geometry') {
                if (!['x', 'y', 'width', 'height'].some(function (key) { return op[key] !== undefined; })) fail('INVALID_GEOMETRY');
                ['x', 'y', 'width', 'height'].forEach(function (key) {
                    if (op[key] !== undefined && (!Number.isFinite(op[key])
                            || (key === 'width' || key === 'height') && op[key] <= 0)) fail('INVALID_GEOMETRY');
                });
                return;
            } else if (op.op === 'set_shape_text' || op.op === 'insert_text_box' || op.op === 'insert_shape') {
                if (typeof op.text !== 'string') fail('INVALID_TEXT');
            } else if (op.op !== 'set_shape_text_format') fail('UNKNOWN_OPERATION');
            if (op.list !== undefined && !['none', 'bullet', 'numbered'].includes(op.list)) fail('INVALID_LIST');
            ['bold', 'italic'].forEach(function (key) { if (op[key] !== undefined && typeof op[key] !== 'boolean') fail('INVALID_FORMAT'); });
            if (op.size !== undefined && (!Number.isFinite(op.size) || op.size < 1 || op.size > 400)) fail('INVALID_FONT_SIZE');
            if (op.font !== undefined && (typeof op.font !== 'string' || !op.font.trim())) fail('INVALID_FONT');
            if (op.color !== undefined && (typeof op.color !== 'string' || !/^#[0-9a-f]{6}$/i.test(op.color))) fail('INVALID_COLOR');
            if (op.alignment !== undefined && !['left', 'right', 'center', 'both'].includes(op.alignment)) fail('INVALID_ALIGNMENT');
        }
        function installedFont(name) { return Object.prototype.hasOwnProperty.call(AscFonts.Xxb, name); }
        var scriptFontKeys = Object.keys(fontSlots).filter(function (key) { return key !== 'font'; });
        function scriptFontChanges(keys, fonts, changes) {
            return keys.filter(function (key) { return changes[key] !== fonts[key]; });
        }
        function setScriptFonts(raw, changes, keys) {
            keys.forEach(function (key) { raw.Nb[fontSlots[key][0]] = { Fa:changes[key], Na:-1 }; });
        }
        function authoredFonts() {
            var names = new Set(Object.keys(native.et()));
            function addFormat(para, run) {
                var fonts = runFonts(run, para);
                Object.keys(fontSlots).forEach(function (key) { if (fonts[key]) names.add(fonts[key]); });
            }
            function addBody(shape) {
                var doc = content(shape);
                if (!doc) return;
                for (var i = 0; i < doc.GetElementsCount(); i++) {
                    var paragraph = doc.GetElement(i);
                    for (var j = 0; j < paragraph.GetElementsCount(); j++) {
                        var item = paragraph.GetElement(j);
                        if (item.GetClassType() === 'run') addFormat(paragraph.Ia, item.qf);
                        else if (item.GetClassType() === 'hyperlink') paragraph.Ia.aa[j].aa.forEach(function (run) { addFormat(paragraph.Ia, run); });
                    }
                    addFormat(paragraph.Ia, { fa:paragraph.Ia.ib.qa });
                }
            }
            native.Le.concat(native.QM, layouts()).forEach(function (page) {
                drawings(page.rg.Kc).forEach(function (shape) {
                    addBody(shape);
                    if (shapeKind(shape) === 'table') shape.Mc.aa.forEach(function (row) {
                        row.aa.forEach(function (cell) { addBody(cellBody(shape, cell)); });
                    });
                });
            });
            activeThemes().forEach(function (theme) {
                Object.values(theme.eg.bn.nX).forEach(function (name) { if (name) names.add(name); });
            });
            return names;
        }
        function applyFont(p, name) {
            if (installedFont(name)) {
                if (!p.SetFontFamily(name)) fail('FONT_NOT_AVAILABLE');
                return;
            }
            // The SDK renders an authored font through its substitute. Save the authored name.
            p.Ia.vd(true);
            p.Ia.ia(new AscCommonWord.Ls({ hf:{ Fa:name, Na:-1 } }));
            p.Ia.vd(false);
        }
        var conflictExpectedFields = {
            insert_slide:'structureExpected', move_slide:'structureExpected', set_slide_size:'size.expected',
            set_theme_colors:'themeColors.expected', set_theme_fonts:'themeFonts.expected',
            set_master_text_style:'目标 masters[].expected', set_master_background:'目标 masters[].expected',
            insert_master_image:'目标 masters[].expected', replace_master_image:'目标 masters[].expected',
            insert_master_text_box:'目标 masters[].expected', move_master_object:'目标 masters[].expected', delete_master_object:'目标 masters[].expected',
            set_slide_notes:'目标页的 notes.expected', set_slide_animation:'目标页的 animationsExpected',
            set_slide_section:'sectionsExpected', set_slide_layout:'目标页的 layout.expected',
            reply_slide_comment:'目标页的 comments[].expected', resolve_slide_comment:'目标页的 comments[].expected', delete_slide_comment:'目标页的 comments[].expected',
            set_slide_hidden:'目标页的 expected', add_slide_comment:'目标页的 expected', set_slide_background:'目标页的 expected',
            insert_shape:'目标页的 expected', group_shapes:'目标页的 expected', delete_slide:'目标页的 expected',
            duplicate_slide:'目标页的 expected', insert_text_box:'目标页的 expected', insert_slide_image:'目标页的 expected',
            insert_slide_table:'目标页的 expected', insert_slide_chart:'目标页的 expected', set_slide_transition:'目标页的 expected',
            set_slide_table_cell:'目标对象的 table.expected', set_slide_table_cell_format:'目标对象的 table.expected',
            insert_slide_table_bands:'目标对象的 table.expected', delete_slide_table_bands:'目标对象的 table.expected',
            merge_slide_table_cells:'目标对象的 table.expected', split_slide_table_cell:'目标对象的 table.expected',
            set_slide_table_size:'目标对象的 table.expected', set_slide_hyperlink:'目标对象的 expected（表格内链接取 table.expected）',
            set_shape_text:'目标对象的 expected', set_shape_text_format:'目标对象的 expected', set_shape_geometry:'目标对象的 expected',
            replace_slide_image:'目标对象的 expected', duplicate_shape:'目标对象的 expected', reorder_shape:'目标对象的 expected',
            set_shape_rotation:'目标对象的 expected', set_slide_chart:'目标对象的 expected', delete_shape:'目标对象的 expected',
            set_shape_style:'目标对象的 expected', ungroup_shapes:'目标组合的 expected'
        };
        function deletion(kind, id) { return { deleted:{ kind:kind, id:String(id) } }; }
        function operationMessage(op, code) {
            if (code === 'CONFLICT') return '内容已变化。重新读取并传入 ' + conflictExpectedFields[op] + '。';
            var messages = {
                ANCHOR_EXPIRED:'演示文稿中的位置已变化。请重新打开目标页并选中对象。',
                NO_SELECTION:'请先在幻灯片上选中对象。',
                UNSUPPORTED_SELECTION:'请选中幻灯片上的顶层对象，再提交编辑。',
                INVALID_SCOPE:'请重新选中要编辑的对象。',
                SCOPE_TARGET_EXPIRED:'选中的对象已变化。请重新选择后再编辑。',
                SCOPE_VIOLATION:'请只编辑已选中的对象，或重新选择编辑范围。',
                CONFLICT_OR_BUSY:'请等编辑器空闲或其他协作者释放对象，再重新读取并重试。',
                UNKNOWN_ACTION:'请使用演示文稿支持的读取或编辑命令。',
                UNKNOWN_OPERATION:'请从演示文稿的编辑工具列表中选择操作。',
                INVALID_OPS:'请一次提交 1 至 50 项编辑操作。',
                UNSUPPORTED_CONTENT:'请改选普通文本对象，或在编辑器中处理不支持的内容。',
                INVALID_IMAGE:'请传入 PNG 或 JPEG 图片的 Base64 dataUrl。',
                IMAGE_UPLOAD_FAILED:'图片上传失败。请检查图片文件后重新上传。',
                INVALID_ALIGNMENT:'请选择 left、right、center 或 both 对齐方式。',
                INVALID_COLOR:'请使用 #RRGGBB 格式的颜色值，需要去除填充或描边时使用 none。',
                INVALID_FONT:'请填写非空的字体名称。',
                INVALID_FONT_SIZE:'请填写 1 至 400 磅的字号。',
                ANIMATION_NOT_FOUND:'重新读取该页 animations，核对动画序号和目标位置。',
                ANIMATION_SEQUENCE_UNSUPPORTED:'该页已有复杂触发或对象组合动画，请在 PowerPoint 的动画窗格中编辑。',
                INVALID_SECTION_CHANGE:'新增填节名，改名填节 ID 和新名称并可移入所选页，移入填节 ID 和页 ID，移除只填节 ID。',
                INVALID_ANIMATION_CHANGE:'新增填写对象和效果，改动已有动画填写序号，调序另填目的序号。',
                SECTION_NOT_FOUND:'重新读取 sections 并核对节的 ID。',
                SLIDE_COMMENT_NOT_FOUND:'重新读取该页的 comments 并核对批注 ID。',
                SLIDE_COMMENT_RESOLVED:'批注已经解决，重开后才能回复。',
                INVALID_LINE_POINTS:'线条只使用不同的起点和终点，不传位置、宽高、填充或文字。其他形状只使用位置和宽高。',
                CANNOT_GROUP_SHAPES:'选同一页至少两个不同的顶层对象。占位符、锁定或组内对象不能直接组合。',
                CANNOT_UNGROUP_SHAPES:'使用目标页顶层组合的对象 ID。',
                GROUP_MEMBER_STRUCTURE:'先取消组合，再删除、复制或调整该成员层级。',
                TARGET_NOT_TABLE:'请在目标页选择原生表格对象。',
                INVALID_TABLE_CELL:'请使用当前表格中存在的单元格地址。',
                INVALID_TABLE_RANGE:'检查 tableRange 的顺序及边界。整行列删除后至少保留一行一列。',
                TABLE_PARTIAL_MERGE:'所选矩形只包含已有合并格的一部分。请选中整个合并格，或先拆分后再合并。',
                TABLE_MERGE_CONTINUATION:'该位置属于合并区域，请编辑其左上角。',
                TABLE_CELL_NOT_MERGED:'请选择已合并区域的左上角。',
                TABLE_SPLIT_FAILED:'编辑器无法按现有列宽拆分，请检查单元格宽度和边距。',
                TABLE_MERGE_FAILED:'编辑器未合并所选矩形。请重读 table，选择覆盖完整单元格和已有合并区的范围。',
                INVALID_TABLE_WIDTHS:'按现有列顺序提供每列宽度，单位为磅。',
                TABLE_ROW_HEIGHT_TOO_SMALL:'请增加表格高度，以容纳各行边距和边框。',
                UNSUPPORTED_STYLE:'填充和描边适用于形状，外阴影适用于形状和图片。',
                LINE_TRANSPARENCY_NEEDS_SOLID:'先设置描边实色，再设描边透明度。',
                ARROW_SIZE_NEEDS_TYPE:'先设置箭头类型，再设置大小。',
                INVALID_ROTATION:'指定旋转角度或至少一个翻转方向。',
                LAYOUT_NOT_FOUND:'重新读取 layouts，并使用当前文稿的版式 ID。',
                LAYOUT_HAS_NO_TITLE:'该版式没有标题占位符。要写标题请按 layouts 的 placeholders 换一个含 title 的版式。',
                INVALID_LAYOUT_CONTENT:'正文份数多于该版式的正文占位符。按 layouts 的 placeholders 选版式；单栏内容用 body，栏内换行分段。',
                FONT_NOT_AVAILABLE:'请选择 fonts 中的已安装字体或本文稿已有的字体。保留原样式时可省略对应字体字段。',
                SLIDE_SIZE_UNMEASURABLE:'存在无法测量的对象。先检查对象位置和尺寸，再调整幻灯片尺寸。',
                THEME_COLORS_NOT_FOUND:'从 themeColors.available 选择配色名称。',
                MASTER_NOT_FOUND:'重新读取 masters 并选择当前母版 ID。',
                MASTER_OBJECT_NOT_FOUND:'在该母版 objects 中选择可编辑的普通对象。',
                EMPTY_MASTER_CHANGE:'请至少指定一个要更新的属性。',
                UNSUPPORTED_NOTES:'讲者备注中有当前工具无法安全替换的内容。请在编辑器中检查备注。',
                INVALID_CHART_DATA:'类别与各系列数据必须等长。饼图只接受一个非负值系列。',
                UNSUPPORTED_CHART:'请选择单一绘图区、无图片样式的簇状柱形图、折线图或饼图。',
                PIE_HAS_NO_AXES:'饼图不能设置坐标轴标题。',
                CHART_SERIES_NOT_FOUND:'使用图表读回中存在的系列索引。',
                INVALID_HYPERLINK:'给文字加链接请填写 textRange.exactText，给整个对象加链接请填 objectClick:true。网址与跳转页二选一。',
                HYPERLINK_NOT_FOUND:'重新读取链接，选择已有链接的完整文字范围。',
                HYPERLINK_OVERLAP:'请选完整的已有链接或一段未链接的文字。',
                INVALID_TEXT:'传入完整的文字字符串，段落之间用换行，清空传空字符串。',
                INVALID_LINE_SPACING:'行距只选倍数或固定磅数。',
                INVALID_TEXT_RANGE:'目标中找不到这段文字，或文字范围无效。请确认形状或单元格，并填写准确原文。多段使用偏移时须指定 paragraph。',
                AMBIGUOUS_TEXT_RANGE:'目标中这段文字出现多次。请提供更长的唯一原文，或指定 paragraph 和段内起止偏移。',
                DELETE_SHAPE_UNSUPPORTED_TIMING:'删除对象可能改变本页的动画。请先在 PowerPoint 动画窗格处理动画。',
                UNSUPPORTED_TIMING:'移动对象可能丢失本页的动画。请先在 PowerPoint 动画窗格处理动画。',
                INVALID_FORMAT:'格式参数为空或类型错误。请按文字、表格或形状操作填写支持的字段。',
                INVALID_GEOMETRY:'位置或宽高不是有效几何值。请使用有限坐标和正数宽高，单位为磅。',
                INVALID_LINE_WIDTH:'描边宽度无效。请按磅填写受支持的宽度。',
                INVALID_LIST:'列表类型无效。请使用 none 或 bullet。',
                INVALID_PARAGRAPH:'目标段落索引不存在。请从 paragraphs 选取段落，或指定唯一原文。',
                INVALID_SHAPE:'对象不在目标页或类型不匹配。请重读目标页的 shapes，选择支持的对象。',
                TARGET_NOT_ON_SLIDE:'对象不在目标页或类型不匹配。请重读目标页的 shapes，选择支持的对象。',
                TARGET_NOT_TEXT_SHAPE:'对象不在目标页或类型不匹配。请重读目标页的 shapes，选择支持的对象。',
                TARGET_NOT_IMAGE:'对象不在目标页或类型不匹配。请重读目标页的 shapes，选择支持的对象。',
                INVALID_SHAPE_INDEX:'页序或层级索引无效。请重读 slides 和目标页的对象顺序。',
                INVALID_SLIDE:'页序或层级索引无效。请重读 slides 和目标页的对象顺序。',
                INVALID_SLIDE_INDEX:'页序或层级索引无效。请重读 slides 和目标页的对象顺序。',
                INVALID_TABLE_VALUES:'表格数据形状无效。请提供等宽的行，或使 values 尺寸与 tableRange 一致。',
                INVALID_TRANSITION:'切换效果或子类型无效。请从支持的效果选择适用的 variant，并至少指定一项要改的设置。',
                INVALID_TRANSITION_VARIANT:'切换效果或子类型无效。请从支持的效果选择适用的 variant，并至少指定一项要改的设置。',
                UNSUPPORTED_TRANSITION:'切换效果或子类型无效。请从支持的效果选择适用的 variant，并至少指定一项要改的设置。',
                INVALID_TRANSITION_DURATION:'切换时长超出范围。请使用大于 0 且不超过 60 的秒数。',
                LAST_SLIDE_REQUIRED:'文稿必须保留至少一页。请先添加新页再删除此页。',
                UNSUPPORTED_DUPLICATE_SHAPE:'该对象无法保真复制。请改选普通独立形状，或在 PowerPoint 中复制。',
                UNSUPPORTED_GEOMETRY:'对象受版式、分组或类型限制。请改选可独立调整的对象，或在 PowerPoint 中修改版式或组合。',
                UNSUPPORTED_ROTATION:'对象受版式、分组或类型限制。请改选可独立调整的对象，或在 PowerPoint 中修改版式或组合。',
                SLIDE_NOT_FOUND:'重新读取页序，使用当前幻灯片 ID。'
            };
            return messages[code];
        }
        function characterRange(value, range) {
            if (range.exactText !== undefined ? range.start !== undefined || range.end !== undefined
                    : range.start === undefined || range.end === undefined) fail('INVALID_TEXT_RANGE');
            var start = range.exactText === undefined ? range.start : value.indexOf(range.exactText);
            var end = range.exactText === undefined ? range.end : start + range.exactText.length;
            function cutsPair(offset) {
                var low = value.charCodeAt(offset), high = value.charCodeAt(offset - 1);
                return low >= 0xDC00 && low <= 0xDFFF && high >= 0xD800 && high <= 0xDBFF;
            }
            if (!(start >= 0 && end > start && end <= value.length) || cutsPair(start) || cutsPair(end)) fail('INVALID_TEXT_RANGE');
            if (range.exactText !== undefined && start !== value.lastIndexOf(range.exactText)) fail('AMBIGUOUS_TEXT_RANGE');
            return [start, end];
        }
        function locateTextRange(op, count, paragraphText) {
            var index = op.paragraph, exact = op.textRange.exactText;
            if (index === undefined && exact !== undefined) {
                for (var p = 0; p < count; p++) {
                    if (!paragraphText(p).includes(exact)) continue;
                    if (index !== undefined) fail('AMBIGUOUS_TEXT_RANGE');
                    index = p;
                }
            } else if (index === undefined && count === 1) index = 0;
            if (index === undefined || index >= count) fail('INVALID_TEXT_RANGE');
            var value = paragraphText(index);
            return { index:index, value:value, range:characterRange(value, op.textRange) };
        }
        function applyCharacterFormat(p, requested, range, shape) {
            function styled(raw, effective) {
                var changes = effective || requested;
                var font = changes.font;
                var slots = scriptFontKeys.filter(function (key) { return changes[key] !== undefined; });
                var next = raw.La();
                if (changes.underlineStyle !== undefined) next.Di = changes.underlineStyle === 'none' ? false
                    : changes.underlineStyle === 'single' ? true : underlineNames.indexOf(changes.underlineStyle);
                if (changes.strikethrough !== undefined) { next.Lh = changes.strikethrough === 'single'; next.Gj = changes.strikethrough === 'double'; }
                if (changes.baseline !== undefined) next.ti = baselineNames.indexOf(changes.baseline);
                if (changes.characterSpacing !== undefined) next.dc = changes.characterSpacing / ptPerMm;
                if (range) {
                    if (font !== undefined) next.Nb.ou(font, -1);
                    if (changes.bold !== undefined) next.gd = changes.bold;
                    if (changes.italic !== undefined) next.Fe = changes.italic;
                    if (changes.size !== undefined) next.Pb = Math.ceil(changes.size * 2) / 2;
                    if (changes.color !== undefined) next.hb = makeFill(changes.color).zl;
                    setScriptFonts(next, changes, slots);
                }
                return next;
            }
            if (!range) {
                for (var i = 0; i < p.GetElementsCount(); i++) {
                    var run = p.GetElement(i).qf;
                    run.Dj(styled(run.fa));
                }
                p.Ia.ib.py(styled(p.Ia.ib.qa));
                return;
            }
            var offset = 0;
            // Snapshot run identities before splitting. The SDK moves native character nodes and records each split.
            var runs = Array.from({ length:p.GetElementsCount() }, function (_, i) { return p.GetElement(i).qf; });
            runs.forEach(function (run) {
                var words = runText(run), start = Math.max(0, range[0] - offset), end = Math.min(words.length, range[1] - offset);
                offset += words.length;
                if (end <= start) return;
                var effective = changedFields(requested, runFormat(run, p.Ia, shape));
                if (!runFields.some(function (key) { return key in effective; })) return;
                var index = p.Ia.aa.indexOf(run), next = styled(run.fa, effective);
                if (end < words.length) p.Ia.Ef(index + 1, run.$Oa(Array.from(words.slice(0, end)).length));
                if (start > 0) {
                    run = run.$Oa(Array.from(words.slice(0, start)).length);
                    p.Ia.Ef(index + 1, run);
                }
                run.Dj(next);
            });
        }
        function applyParagraphFormat(p, changes) {
            var raw = p.Ia.fa.La();
            if (changes.lineSpacing) {
                var line = changes.lineSpacing;
                raw.dc.uj = line.multiple !== undefined ? window.Asc.LB : window.Asc.EM;
                raw.dc.wc = line.multiple !== undefined ? line.multiple : line.points / ptPerMm;
            }
            if (changes.spaceBefore !== undefined) { raw.dc.Bj = changes.spaceBefore / ptPerMm; raw.dc.b5 = undefined; }
            if (changes.spaceAfter !== undefined) { raw.dc.Ng = changes.spaceAfter / ptPerMm; raw.dc.Z4 = undefined; }
            if (changes.firstLineIndent !== undefined) raw.Zb.Qe = changes.firstLineIndent / ptPerMm;
            p.Ia.Dj(raw);
        }
        function styleEdit(shape, op) {
            var current = style(shape);
            shapeStyleKeys.forEach(function (key) {
                if (equal(op[key], current[key])) delete op[key];
            });
            var hasStroke = lineStyleKeys.some(function (key) { return op[key] !== undefined; });
            if (shapeKind(shape) !== 'shape' && (shapeKind(shape) !== 'image' || op.fill !== undefined || hasStroke)) fail('UNSUPPORTED_STYLE');
            var line;
            if (hasStroke) {
                line = shape.la.Ig?.mb() || new AscFormat.Uq();
                if (op.lineColor !== undefined) line.vb = makeFill(op.lineColor).zl;
                if (op.lineTransparency !== undefined) {
                    var paint = line.vb || shape.ad?.vb;
                    if (paint?.fill?.type !== window.Asc.c_oAscFill.FILL_TYPE_SOLID) fail('LINE_TRANSPARENCY_NEEDS_SOLID');
                    line.vb = paint.mb(); line.vb.Sj = null;
                    setTransparency(line.vb.fill.color, op.lineTransparency);
                }
                if (op.lineWidth !== undefined) line.w = Math.round(op.lineWidth * 12700);
                if (op.lineDash !== undefined) line.ZJ = borderDashes.indexOf(op.lineDash);
                [['startArrow','Sq'], ['endArrow','Ko']].forEach(function (entry) {
                    var name = entry[0], key = entry[1], size = op[name + 'Size'];
                    if (op[name] === undefined && size === undefined) return;
                    var arrow = (line[key] || shape.ad?.[key])?.mb() || new AscFormat.Dha();
                    if (op[name] !== undefined) arrow.type = arrowTypes.indexOf(op[name]);
                    if (size) {
                        if (!arrow.type) fail('ARROW_SIZE_NEEDS_TYPE');
                        arrow.w = arrowSizes.indexOf(size.width); arrow.Rk = arrowSizes.indexOf(size.length);
                    }
                    line[key] = arrow;
                });
            }
            if (op.fill !== undefined) shape.la.Xf(makeFill(op.fill, op.mediaPath).zl);
            if (hasStroke) shape.la.Nn(line);
            if (op.shadow !== undefined) setOuterShadow(shape, op.shadow);
        }
        function apply(shape, op) {
            if (op.op === 'set_shape_geometry') {
                var authored = ['x', 'y', 'width', 'height'].filter(function (key) { return op[key] !== undefined; });
                if (geometryMatches(geometry(shape), op, authored)) return;
                var transform = localTransform(shape);
                if (!transform) {
                    var inherited = inheritedTransform(shape);
                    if (!shape.la || !inherited) fail('UNSUPPORTED_GEOMETRY');
                    transform = inherited.mb();
                    shape.la.EB(transform);
                    transform.Yd(shape.la);
                }
                var setters = { x:'Pj', y:'Qj', width:'Po', height:'mp' };
                Object.keys(setters).forEach(function (key) {
                    if (op[key] !== undefined) transform[setters[key]](op[key] * 25.4 / 72);
                });
                return;
            }
            var doc = content(shape), i, p;
            var lines = op.op === 'set_shape_text' ? op.text.split(String.fromCharCode(10)) : null;
            if (op.paragraph !== undefined && op.paragraph >= (lines ? lines.length : doc.GetElementsCount())) fail('INVALID_PARAGRAPH');
            var located = op.textRange && locateTextRange(op, lines ? lines.length : doc.GetElementsCount(),
                function (index) { return lines ? lines[index] : text(doc.GetElement(index)); });
            var range = located ? located.range : null;
            if (located) op = Object.assign({}, op, { paragraph:located.index });
            if (op.lineSpacing && Object.keys(op.lineSpacing).length !== 1) fail('INVALID_LINE_SPACING');
            if (lines) {
                var styles = [];
                for (i = 0; i < doc.GetElementsCount(); i++) {
                    p = doc.GetElement(i);
                    var dominant = null, length = -1;
                    for (var run of inlineRuns(p)) {
                        var count = runText(run).length;
                        if (count > length) { dominant = run.fa.La(); length = count; }
                    }
                    styles.push({ paragraph: p.Ia.fa.La(), mark: p.Ia.ib.qa.La(), run: dominant || p.Ia.ib.qa.La() });
                }
                for (i = 0; i < lines.length; i++) {
                    var style = styles[Math.min(i, styles.length - 1)];
                    if (i < doc.GetElementsCount()) {
                        p = doc.GetElement(i);
                        // Unchanged paragraphs retain every run, including local emphasis.
                        if (text(p) === lines[i]) continue;
                        p.RemoveAllElements();
                    } else { p = Api.CreateParagraph(); doc.AddElement(i, p); }
                    p.AddText(lines[i]);
                    p.Ia.Dj(style.paragraph.La()); p.Ia.ib.py(style.mark.La());
                    for (var k = 0; k < p.GetElementsCount(); k++) p.GetElement(k).qf.Dj(style.run.La());
                }
                for (i = doc.GetElementsCount() - 1; i >= lines.length; i--) doc.RemoveElement(i);
            }
            for (i = 0; i < doc.GetElementsCount(); i++) {
                if (op.paragraph !== undefined && op.paragraph !== i) continue;
                p = doc.GetElement(i);
                var changes = Object.assign({}, op);
                var para = Object.assign(paragraphFormat(p.Ia.ym(false).Fb.dc ? p.Ia.ym(false).Fb : p.Ia.fa, p.Ia.fa, shape), {
                    alignment:p.GetParaPr().GetJc(), list:listKind(p.Ia.ym(false).Fb.Oe)
                });
                Object.keys(para).forEach(function (key) {
                    if (equal(changes[key], para[key])) delete changes[key];
                });
                if (changes.list === 'numbered') fail('INVALID_LIST');
                if (!range) {
                    var runs = inlineRuns(p);
                    if (!runs.length) runs = [p.Ia.aa[p.Ia.aa.length - 1]];
                    var formats = runs.filter(function (run) { return runText(run) || runs.length === 1; })
                        .map(function (run) { return runFormat(run, p.Ia, shape); });
                    runFields.forEach(function (key) {
                        if (formats.length && formats.every(function (format) { return equal(format[key], changes[key]); })) delete changes[key];
                    });
                }
                if (range) applyCharacterFormat(p, changes, range, shape);
                else {
                    var scriptKeys = scriptFontKeys.filter(function (key) { return changes[key] !== undefined; });
                    var keys = changedKeys(changes);
                    var mark = keys.length && p.Ia.ib.qa.La();
                    if (changes.font !== undefined) applyFont(p, changes.font);
                    if (changes.bold !== undefined) p.SetBold(changes.bold);
                    if (changes.italic !== undefined) p.SetItalic(changes.italic);
                    if (changes.size !== undefined) p.SetFontSize(changes.size * 2);
                    if (changes.color !== undefined) p.SetColor(parseInt(changes.color.slice(1, 3), 16), parseInt(changes.color.slice(3, 5), 16), parseInt(changes.color.slice(5), 16), false);
                    // Paragraph setters replace the end mark, including unrelated language properties.
                    if (keys.length) {
                        var updated = p.Ia.ib.qa.La();
                        keys.forEach(function (key) { mark[key] = updated[key]; });
                        p.Ia.ib.py(mark);
                    }
                    if (characterFields.some(function (key) { return changes[key] !== undefined; })) applyCharacterFormat(p, changes, null, shape);
                    if (scriptKeys.length) {
                        var end = p.Ia.aa[p.Ia.aa.length - 1];
                        var markKeys = scriptFontChanges(scriptKeys, runFonts(end, p.Ia), changes);
                        for (var j = 0; j < p.GetElementsCount(); j++) {
                            var run = p.GetElement(j).qf;
                            var slots = scriptFontChanges(scriptKeys, runFonts(run, p.Ia), changes);
                            if (!slots.length) continue;
                            var raw = run.fa.La(); setScriptFonts(raw, changes, slots); run.Dj(raw);
                        }
                        if (markKeys.length) {
                            var endProps = p.Ia.ib.qa.La(); setScriptFonts(endProps, changes, markKeys); p.Ia.ib.py(endProps);
                        }
                    }
                }
                if (paragraphFields.some(function (key) { return changes[key] !== undefined; })) applyParagraphFormat(p, changes);
                if (changes.alignment !== undefined) p.GetParaPr().SetJc(changes.alignment);
                if (changes.list !== undefined) {
                    var bullet = p.Ia.fa.Oe ? p.Ia.fa.Oe.mb() : Api.CreateBullet('').Oe;
                    bullet.Vg = Api.CreateBullet(changes.list === 'bullet' ? '•' : '').Oe.Vg;
                    p.GetParaPr().SetBullet({ Oe:bullet });
                }
            }
            if (op.textBox) applyTextBox(shape, op.textBox);
            var authored = shape.Yc.Sm;
            if (authored?.Is && (authored.Is.type === AscFormat.Ikb || op.textBox && authored.Is.type === AscFormat.lDb)) {
                // Native fit recalculation also follows later text and spacing edits.
                // Clear the previous fit so the SDK measures against the unscaled text.
                if (authored.Is.type === AscFormat.Ikb && authored.Is.Vea != null) {
                    authored = authored.mb();
                    authored.Is.Vea = authored.Is.sja = null;
                    shape.Yc.$o(authored);
                }
                shape.vu(true, false);
                if (shape.Yc.Sm !== authored) {
                    var fitted = authored.mb();
                    fitted.Is = shape.Yc.Sm.Is.vm();
                    shape.Yc.$o(fitted);
                }
            }
            return range ? located.value.slice(range[0], range[1]) : undefined;
        }
        function insert(target, op) {
            var slide = Api.CreateSlide(), index = native.Le.indexOf(target.slide) + 1;
            if (op.layoutId !== undefined) {
                var layout = layoutFor(op.layoutId);
                var slots = layout.rg.Kc.filter(function (shape) {
                    var slot = placeholder(shape);
                    return slot && !['date','footer','header','slide-number'].includes(slot.kind);
                });
                var title = slots.find(function (shape) { return ['title','centered-title'].includes(placeholder(shape).kind); });
                var columns = slots.filter(function (shape) { return shape !== title && content(shape); });
                var values = op.bodyColumns || (op.body ? [op.body] : []);
                if (op.title && !title) fail('LAYOUT_HAS_NO_TITLE');
                if (values.length > columns.length) fail('INVALID_LAYOUT_CONTENT');
                slide.Slide.cD(layout);
                slots.forEach(function (template) {
                    var shape = template.Xn();
                    shape.Yd(slide.Slide);
                    if (shape.hae) shape.hae();
                    slide.Slide.xva(slide.Slide.rg.Kc.length, shape);
                    var value = template === title ? op.title : values[columns.indexOf(template)];
                    if (value !== undefined && content(shape)) apply(shape, { op:'set_shape_text', text:value, font:op.font,
                        size:template === title ? op.titleSize : op.bodySize, color:template === title ? op.titleColor : op.bodyColor });
                });
                addNotes(slide.Slide);
            } else {
                slide.Slide.cD(target.slide.Rs);
                var width = native.YA() * 36000, height = native.xC() * 36000;
                [op.title, op.body || ''].forEach(function (value, i) {
                    var shape = Api.CreateShape('rect', width * 0.84, height * (i ? 0.62 : 0.18),
                        Api.CreateNoFill(), Api.CreateStroke(0, Api.CreateNoFill()));
                    shape.SetPosition(width * 0.08, height * (i ? 0.30 : 0.07));
                    slide.AddObject(shape);
                    apply(shape.fg, { op:'set_shape_text', text:value, font:op.font,
                        size:i ? (op.bodySize === undefined ? 20 : op.bodySize) : (op.titleSize === undefined ? 32 : op.titleSize),
                        bold:!i, color:i ? (op.bodyColor || '#333333') : (op.titleColor || '#172b4d'), alignment:'left' });
                });
            }
            slide.Slide.uJe(index);
            slide.Slide.vFc(native.YA(), native.xC());
            // Aod/Mfd are the same history-backed insert/remove primitives used by the editor UI.
            native.Aod(index, slide.Slide);
            native.Le.forEach(function (item, position) { item.rgh(position); });
            return slide.Slide;
        }
        function setLayout(slide, layout) {
            var previous = slide.rg.Kc.map(function (shape) { return inheritedTransform(shape); });
            var slots = new Set(layout.rg.Kc.map(placeholder).filter(Boolean).map(function (slot) { return slot.index; }));
            slide.cD(layout);
            slide.rg.Kc.forEach(function (shape, index) {
                var slot = placeholder(shape);
                // PowerPoint resolves the slide placeholder by index in its layout. The
                // SDK can still draw it from the master when that slot is missing.
                if (slot && !slots.has(slot.index) && !localTransform(shape) && previous[index])
                    restoreTransform(shape, transformState(previous[index]));
            });
            slide.rri();
        }
        function changedKeys(op) {
            var map = { bold: ['gd'], italic: ['Fe'], font: ['hf', 'Nb'], size: ['Pb'], color: ['hb', 'va', 'Tg'] }, keys = [];
            Object.keys(map).forEach(function (key) { if (op[key] !== undefined) keys = keys.concat(map[key]); });
            return keys;
        }
        var session = window.docsysPresentationSession || (window.docsysPresentationSession = Date.now() + ':' + Math.random());
        function uploadMedia(images, continuation) {
            if (!images.length) { continuation([]); return; }
            AscCommon.gda(Api, images.map(function (image) { return image.dataUrl; }), function (uploaded) {
                if (uploaded.length !== images.length || uploaded.some(function (item) { return !item.path.startsWith('media/'); })) {
                    response.error = 'IMAGE_UPLOAD_FAILED'; send(); return;
                }
                var paths = uploaded.map(function (item, index) {
                    var path = item.path.slice('media/'.length), image = images[index];
                    request.imageKeys[path] = request.imageKeys[image.dataUrl] || image;
                    return path;
                });
                continuation(paths);
            }, null, true);
        }
        // ---- AI round undo (presentation-undo-v1) ----
        // Entries carry the op index; replaying the flattened timeline newest-first
        // (the Java service already reverses the batch array) keeps every anchor valid
        // at its own undo moment, mirroring the spreadsheet undo design.
        var undoEntries = null;
        var undoBlockerKinds = {
            'presentation-delete-shape': '删除的形状', 'presentation-delete-slide': '删除的幻灯片',
            'presentation-group': '分组变更', 'presentation-style': '形状样式', 'presentation-background': '幻灯片背景',
            'presentation-animation': '动画', 'presentation-sections': '分节', 'presentation-visibility': '形状可见性',
            'presentation-comment': '批注', 'presentation-transition': '切换效果',
            'set_shape_text_format': '字符与段落格式', 'set_shape_style': '形状样式', 'set_slide_background': '幻灯片背景',
            'set_slide_animation': '动画', 'set_slide_transition': '切换效果', 'set_slide_notes': '演讲者备注',
            'set_slide_layout': '版式', 'set_slide_size': '幻灯片尺寸', 'set_theme_fonts': '主题字体', 'set_theme_colors': '主题颜色',
            'set_shape_hyperlink': '超链接', 'set_text_hyperlink': '文字超链接', 'replace_slide_image': '图片替换',
            'set_chart': '图表修改', 'delete_chart': '图表删除', 'replace_matches': '批量替换',
            'insert_table_row': '表格插行', 'delete_table_row': '表格删行', 'insert_table_column': '表格插列',
            'delete_table_column': '表格删列', 'set_table_column_widths': '表格列宽', 'set_table_cell_format': '表格单元格格式',
            'set_table_cell_text': '表格单元格文字', 'group_shapes': '组合', 'ungroup_shapes': '取消组合',
            'reorder_shape': '形状层级', 'move_slide': '幻灯片顺序', 'set_master_text_style': '母版文字样式',
            'set_master_background': '母版背景', 'replace_master_image': '母版图片', 'move_master_object': '母版对象位置',
            'delete_master_object': '母版对象删除', 'insert_master_image': '母版图片插入', 'insert_master_text_box': '母版文本框插入',
            'add_slide_comment': '幻灯片批注', 'reply_slide_comment': '批注回复', 'edit_slide_comment': '批注编辑',
            'delete_slide_comment': '批注删除', 'set_shape_visibility': '形状可见性'
        };
        function undoShapeLabel(slide, shape) {
            try { return objectLabel(slide, shape); } catch (error) { return '形状'; }
        }
        function undoUniformFormatFields(before, after) {
            // Whole-text uniform fields only: a range format change on previously
            // uniform runs is exactly undone by writing the before value over all runs.
            var fields = {};
            Object.keys(runFieldTable).forEach(function (key) {
                function uniform(state) {
                    var values = new Set();
                    state.paragraphs.forEach(function (paragraph) {
                        paragraph.runs.forEach(function (run) { values.add(JSON.stringify(run.format[key] == null ? null : run.format[key])); });
                    });
                    return values.size === 1 ? Array.from(values)[0] : undefined;
                }
                var from = uniform(before), to = uniform(after);
                if (from !== undefined && from !== to) fields[key] = JSON.parse(from);
            });
            return fields;
        }
        function collectUndoEntry(index, op, change, target) {
            if (!undoEntries || !change) return;
            var kind = change.kind;
            function shapeIds() {
                return { slideId: String(target.slide.Ya), shapeId: String(target.shape.Ya), name: undoShapeLabel(target.slide, target.shape) };
            }
            if (kind === 'presentation-text') {
                if (change.before.text !== change.after.text)
                    undoEntries.push(Object.assign({ seq: index, type: 'text', beforeText: change.before.text, afterText: change.after.text,
                        locationKey: 't:' + target.slide.Ya + ':' + target.shape.Ya, label: shapeIds().name + ' · 文字' }, shapeIds()));
                else {
                    var fields = undoUniformFormatFields(change.before, change.after);
                    if (Object.keys(fields).length)
                        undoEntries.push(Object.assign({ seq: index, type: 'format', fields: fields,
                            beforeText: change.before.text, afterText: change.after.text,
                            locationKey: 'f:' + target.slide.Ya + ':' + target.shape.Ya, label: shapeIds().name + ' · 格式' }, shapeIds()));
                    else undoEntries.push({ seq: index, type: 'blocker', label: '「' + shapeIds().name + '」的局部字符格式' });
                }
            } else if (kind === 'presentation-geometry') {
                undoEntries.push(Object.assign({ seq: index, type: 'geometry', before: change.before, after: change.after,
                    locationKey: 'g:' + target.slide.Ya + ':' + target.shape.Ya, label: shapeIds().name + ' · 位置尺寸' }, shapeIds()));
            } else if (kind === 'presentation-insert-slide') {
                undoEntries.push({ seq: index, type: 'delete_slide', slideId: change.slideId,
                    slideIndex: change.index, label: '新增幻灯片' });
            } else if (kind === 'presentation-insert-shape' || kind === 'duplicate_shape') {
                undoEntries.push({ seq: index, type: 'delete_shape', slideId: change.shapeId && String(target.slide.Ya),
                    shapeId: change.shapeId, slideIndex: change.slideIndex, shapeIndex: change.shapeIndex,
                    label: '新增的形状（第 ' + ((change.slideIndex !== undefined ? change.slideIndex : native.Le.indexOf(target.slide)) + 1) + ' 页）' });
            } else undoEntries.push({ seq: index, type: 'blocker', label: undoBlockerKinds[kind] || '结构修改（' + kind + '）' });
        }
        function buildPresentationUndo(entries) {
            var undo = { kind: 'presentation-undo-v1', restores: [], inverses: [], blockers: [] }, seen = new Set();
            entries.forEach(function (entry) {
                if (entry.type === 'blocker') {
                    if (!seen.has(entry.label)) { seen.add(entry.label); undo.blockers.push({ label: entry.label }); }
                } else if (entry.type === 'delete_slide' || entry.type === 'delete_shape') undo.inverses.push(entry);
                else undo.restores.push(entry);
            });
            return undo;
        }
        function undoFindSlide(slideId) {
            return native.Le.find(function (slide) { return String(slide.Ya) === String(slideId); }) || null;
        }
        function undoFindShape(slide, shapeId) {
            var found = null;
            (function walk(shapes) {
                shapes.forEach(function (shape) {
                    if (String(shape.Ya) === String(shapeId)) found = shape;
                    if (shape.Kc) walk(shape.Kc);
                });
            })(slide.rg.Kc);
            return found;
        }
        function undoResolveTarget(entry) {
            var slide = undoFindSlide(entry.slideId);
            if (!slide) return null;
            var shape = entry.shapeId !== undefined ? undoFindShape(slide, entry.shapeId) : null;
            return shape || entry.shapeId === undefined ? { slide: slide, shape: shape } : null;
        }
        function undoRestoreConflict(entry) {
            try {
                var located = undoResolveTarget(entry);
                if (!located) return '该处在 AI 修改后又被编辑或无法再定位';
                if (entry.type === 'text' || entry.type === 'format')
                    return state(located.shape).text === entry.afterText ? null : '该处在 AI 修改后又被编辑或无法再定位';
                if (entry.type === 'geometry')
                    return equal(geometry(located.shape), entry.after) ? null : '该处在 AI 修改后又被编辑或无法再定位';
            } catch (error) { return '无法再定位该位置'; }
            return null;
        }
        function flattenPresentationUndo(batches) {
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
        function undoPresentationPrepare(batches, force) {
            var units = flattenPresentationUndo(batches), conflicts = [], latest = new Set(), blockers = [], targets = [], seenTargets = new Set();
            batches.forEach(function (batch) {
                (batch && batch.blockers || []).forEach(function (item) { if (item && item.label) blockers.push({ label: item.label }); });
            });
            units.forEach(function (entries) {
                entries.forEach(function (unit) {
                    var entry = unit.entry;
                    if (unit.kind === 'restore' && entry.locationKey && latest.has(entry.locationKey)) return;
                    if (entry.locationKey) latest.add(entry.locationKey);
                    try {
                        var located = undoResolveTarget(entry);
                        if (located) {
                            var shape = located.shape;
                            while (shape && shape.group) shape = shape.group;
                            var key = located.slide.Ya + ':' + (shape ? shape.Ya : 'slide');
                            if (!seenTargets.has(key)) {
                                seenTargets.add(key);
                                targets.push(shape ? { slide: located.slide, shape: shape } : { slide: located.slide });
                            }
                        }
                    } catch (error) { /* unresolved anchors surface as per-entry skips at apply */ }
                    if (unit.kind !== 'restore') return;
                    var reason = undoRestoreConflict(entry);
                    if (reason) conflicts.push({ label: entry.label, reason: reason, key: entry.locationKey });
                });
            });
            if (conflicts.length && !force)
                fail('UNDO_CONFLICT\n以下位置在 AI 修改后又被编辑，未做任何撤销：'
                    + conflicts.map(function (item) { return item.label; }).join('；'));
            return { units: units, conflicts: conflicts, blockers: blockers, targets: targets };
        }
        function applyPresentationRestore(entry) {
            var located = undoResolveTarget(entry);
            if (!located) fail('CHANGED');
            var reason = undoRestoreConflict(entry);
            if (reason) fail('CHANGED');
            if (entry.type === 'text') {
                native.Nga(AscDFH.hod);
                apply(located.shape, { op: 'set_shape_text', text: entry.beforeText });
                native.kd();
            } else if (entry.type === 'format') {
                native.Nga(AscDFH.hod);
                apply(located.shape, Object.assign({ op: 'set_shape_text_format' }, entry.fields));
                native.kd();
            } else if (entry.type === 'geometry') {
                native.Nga(AscDFH.hod);
                apply(located.shape, { op: 'set_shape_geometry', x: entry.before.x, y: entry.before.y, width: entry.before.width, height: entry.before.height });
                native.kd();
            } else fail('UNSUPPORTED_ACTION');
        }
        function applyPresentationInverse(entry) {
            if (entry.type === 'delete_slide') {
                // Freshly inserted slides carry temporary ids that reconcile rewrites,
                // so the recorded position is the only stable anchor.
                var slide = entry.slideIndex !== undefined && entry.slideIndex >= 0 && entry.slideIndex < native.Le.length
                    ? native.Le[entry.slideIndex] : undoFindSlide(entry.slideId);
                if (!slide) fail('CHANGED');
                if (native.Le.length <= 1) fail('CHANGED');
                var position = native.Le.indexOf(slide);
                native.Nga(AscDFH.hod);
                native.Mfd(position);
                native.Le.forEach(function (item, index) { item.rgh(index); });
                native.kd();
                native.pb.Kd.LX(Math.min(position, native.Le.length - 1));
            } else if (entry.type === 'delete_shape') {
                var owner = entry.slideIndex !== undefined && entry.slideIndex >= 0 && entry.slideIndex < native.Le.length
                    ? native.Le[entry.slideIndex] : undoFindSlide(entry.slideId);
                if (!owner) fail('CHANGED');
                var shape = entry.shapeIndex !== undefined && entry.shapeIndex >= 0 && entry.shapeIndex < owner.rg.Kc.length
                    ? owner.rg.Kc[entry.shapeIndex] : undoFindShape(owner, entry.shapeId);
                if (!shape) fail('CHANGED');
                native.Nga(AscDFH.hod);
                owner.o6a(shape.Ib());
                native.kd();
            } else fail('UNSUPPORTED_ACTION');
        }
        function applyPresentationUndo(prepared) {
            var restored = 0, skipped = [];
            var conflictReasons = new Map(prepared.conflicts.map(function (item) { return [item.key, item.reason]; }));
            prepared.units.forEach(function (entries) {
                entries.forEach(function (unit) {
                    if (unit.kind === 'restore' && unit.entry.locationKey && conflictReasons.has(unit.entry.locationKey)) {
                        skipped.push({ label: unit.entry.label, reason: conflictReasons.get(unit.entry.locationKey) });
                        return;
                    }
                    try {
                        if (unit.kind === 'restore') applyPresentationRestore(unit.entry);
                        else applyPresentationInverse(unit.entry);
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
        if (request.action === 'read') response.result = readOnly(request.slide);
        else if (request.action === 'selection') response.result = selection();
        else if (request.action === 'locate') response.result = locateCollaborationAnchor(request.anchor);
        else if (request.action === 'image_sources') {
            var images = [];
            native.Le.forEach(function (slide) { images = images.concat(slideImages(slide)); });
            (native.QM || []).forEach(function (master) {
                var fill = master.rg.qs?.JB?.vb?.fill;
                if (typeof fill?.qj === 'string') images.push(fill.qj);
                master.rg.Kc.forEach(function (shape) { if (shape.kJ) shape.kJ(images); });
            });
            response.result = { images:images.map(function (source) {
                return { source:source, url:AscCommon.dH.Ryc(source) || AscCommon.dH.B2(source) || source };
            }) };
        }
        else if (request.action === 'undo') {
            if (request.documentType !== undefined && request.documentType !== 'slide') fail('UNSUPPORTED_ACTION');
            if (!Array.isArray(request.batches) || !request.batches.length || request.batches.length > 200) fail('INVALID_ARGUMENTS');
            // Conflicts abort before any mutation or lock request, mirroring the Word/spreadsheet undo flow.
            var undoPrepared = undoPresentationPrepare(request.batches, request.force === true);
            if (!undoPrepared.targets.length) {
                response.result = applyPresentationUndo(undoPrepared);
                send();
                return;
            }
            acquired(undoPrepared.targets, function () {
                response.result = applyPresentationUndo(undoPrepared);
            });
            return;
        }
        else if (request.action === 'exec') {
            if (!Array.isArray(request.ops) || !request.ops.length || request.ops.length > 50) fail('INVALID_OPS');
            undoEntries = [];
            var scoped = request.targets !== undefined;
            if (scoped) assertScope(request.targets, request.ops);
            var targets = [], operationTargets = [], fonts = new Set(), preparationError;
            var fontKeys = Object.keys(fontSlots);
            for (var n = 0; n < request.ops.length; n++) {
                try {
                    for (var key of fontKeys) {
                        var font = request.ops[n][key];
                        if (font !== undefined && installedFont(font)) fonts.add(font);
                    }
                    validate(request.ops[n]);
                    var target = anchor(request.ops[n]);
                    operationTargets.push(target); targets.push(target);
                    if (request.ops[n].op === 'add_slide_comment' && target.shape) targets.push({ slide:target.slide });
                    if (request.ops[n].op === 'set_slide_animation' && target.shape) targets.push({ slide:target.slide, shape:target.shape });
                    if (['duplicate_shape', 'reorder_shape', 'ungroup_shapes'].includes(request.ops[n].op)) targets.push({ slide:target.slide });
                    if (target.members) target.members.forEach(function (shape) { targets.push({ slide:target.slide, shape:shape }); });
                    if (request.ops[n].op === 'move_slide') native.Le.forEach(function (slide) { targets.push({ slide:slide }); });
                    if (request.ops[n].op === 'set_slide_layout' || request.ops[n].op === 'set_slide_size') {
                        var affected = request.ops[n].op === 'set_slide_layout' ? [target.slide] : native.Le;
                        affected.forEach(function (slide) {
                            targets.push({ slide:slide });
                            slide.rg.Kc.forEach(function (shape) { targets.push({ slide:slide, shape:shape }); });
                        });
                    }
                }
                catch (error) { if (scoped) throw error; preparationError = error; break; }
            }
            function execute() {
                try {
                acquired(targets, function () {
                if (scoped) assertScope(request.targets, request.ops, operationTargets);
                var results = [], changes = [];
                // Resolve positions once. All later operations use the same locked native objects.
                var targetsByOwner = new Map(), knownFonts;
                var batch = operationTargets.map(function (target, index) {
                    var [kind, owner, readExpected] = expectedTarget(request.ops[index], target);
                    target.expectedOwner = owner;
                    var states = targetsByOwner.get(owner);
                    if (!states) targetsByOwner.set(owner, states = new Map());
                    if (!states.has(kind)) states.set(kind, { base:readExpected(), read:readExpected });
                    return states.get(kind);
                });
                if (request.ops.some(function (op) {
                    return fontKeys.some(function (key) { return op[key] !== undefined && !installedFont(op[key]); });
                })) knownFonts = authoredFonts();
                for (var i = 0; i < request.ops.length; i++) {
                    var op = request.ops[i], target = null, before = null, observed = {}, change = null;
                    try {
                        if (i === operationTargets.length) throw preparationError;
                        var entry = batch[i];
                        target = operationTargets[i];
                        if (!targetPresent(target) || typeof op.expected !== 'string' || op.expected !== entry.base && op.expected !== entry.updated) fail('CONFLICT');
                        for (var key of fontKeys) {
                            var font = op[key];
                            if (font !== undefined && !installedFont(font)
                                    && !knownFonts.has(font)) fail('FONT_NOT_AVAILABLE');
                        }
                        if (op.op === 'delete_slide' && native.Le.length === 1) fail('LAST_SLIDE_REQUIRED');
                        if (target.master) {
                            native.Nga(AscDFH.hod);
                            var receipt = editMaster(target, op);
                            change = { kind:op.op };
                            results.push(Object.assign({ index:i, op:op.op, status:'applied' }, receipt));
                        } else if (op.op === 'set_theme_fonts') {
                            var themes = activeThemes(), saved = themes.map(fontSchemeState);
                            var changed = {};
                            var next = saved.map(function (state, index) {
                                var update = Object.assign({}, state);
                                Object.keys(themeFontFields).forEach(function (key) {
                                    if (op[key] === undefined || op[key] === state[key][0]) return;
                                    update[key] = [op[key], {}];
                                    (changed[key] || (changed[key] = new Set())).add(themes[index]);
                                });
                                return update;
                            });
                            if (!equal(saved, next)) {
                                native.Nga(AscDFH.hod);
                                themes.forEach(function (theme, index) { if (!equal(saved[index], next[index])) setFontScheme(theme, next[index]); });
                                native.QM.forEach(refreshMaster);
                                change = { kind:op.op };
                            }
                            var counts = Object.keys(changed).length ? inheritedFontRuns(changed) : {};
                            results.push({ index:i, op:op.op, status:'applied', inheritedFontRuns:counts });
                        } else if (op.op === 'set_slide_chart' || op.op === 'set_slide_hyperlink') {
                            var shape = target.shape, slide = target.slide;
                            var receipt = { index:i, op:op.op, status:'applied', shapeId:String(shape.Ya), slideId:String(slide.Ya) };
                            if (op.op === 'set_slide_chart') {
                                if (shapeKind(shape) !== 'chart') fail('UNSUPPORTED_CHART');
                                var originalChart = chartRead(shape);
                                native.Nga(AscDFH.hod);
                                editChart(target, op, originalChart);
                                receipt.chart = chartRead(shape);
                                if (!equal(originalChart, receipt.chart)) change = { kind:'presentation-chart' };
                                observed.chartChange = [originalChart, receipt.chart].map(function (chart) {
                                    return [chart.title, { column:'柱形', line:'折线', pie:'饼图' }[chart.chartType], chart.categories.join('、'),
                                        chart.series.map(function (series) { return series.name + ' ' + series.values.join('、'); }).join('，'),
                                        chart.dataLabels ? '显示数据标签' : '隐藏数据标签', '图例 ' + chart.legend,
                                        chart.xAxisTitle, chart.yAxisTitle].filter(Boolean).join(' · ');
                                });
                            } else {
                                var destination = op.url;
                                if (op.targetSlideId) {
                                    var destinationIndex = native.Le.findIndex(function (item) { return String(item.Ya) === op.targetSlideId; });
                                    if (destinationIndex < 0) fail('SLIDE_NOT_FOUND');
                                    destination = slideJump + destinationIndex;
                                }
                                if (Boolean(op.objectClick) === Boolean(op.textRange) || op.url && op.targetSlideId || op.remove && (destination || op.text !== undefined)
                                        || !op.textRange && (op.tableRange || op.paragraph !== undefined || op.text !== undefined || !op.remove && !destination)) fail('INVALID_HYPERLINK');
                                native.Nga(AscDFH.hod);
                                var describeLink = function (item) { return !item ? '［无链接］' : (item.text ? item.text + ' → ' : '') + (item.url || pageLabel(item.targetSlide)); };
                                if (!op.textRange) {
                                    var nv = shape.LHa(), oldLink = nv.gfa;
                                    if (op.remove && !oldLink) fail('HYPERLINK_NOT_FOUND');
                                    var beforeLink = nativeFields(target, ['hyperlink']);
                                    var next = op.remove ? null : oldLink?.mb() || new AscFormat.d7e();
                                    if (next) next.id = destination;
                                    nv.Egd(next);
                                    receipt.hyperlink = next ? linkTarget(next.id) : null;
                                    observed.linkChange = [oldLink && linkTarget(oldLink.id), receipt.hyperlink].map(describeLink);
                                    if (!equal(beforeLink, nativeFields(target, ['hyperlink']))) change = { kind:'presentation-style' };
                                } else {
                                    var table = op.tableRange !== undefined;
                                    if (table && shapeKind(shape) !== 'table') fail('TARGET_NOT_TABLE');
                                    var body = table ? linkCellBody(shape, op.tableRange) : shape;
                                    var doc = content(body);
                                    if (!doc) fail('INVALID_TEXT_RANGE');
                                    var located = locateTextRange(op, doc.GetElementsCount(), function (index) { return text(doc.GetElement(index)); });
                                    var paragraph = doc.GetElement(located.index), range = located.range;
                                    var priorLink = paragraphLinks(paragraph).find(function (item) { return item.start === range[0] && item.end === range[1]; });
                                    var beforeLink = fragment(body);
                                    receipt.hyperlink = editTextLink(paragraph, op, destination, range);
                                    receipt.paragraph = located.index;
                                    observed.linkChange = [priorLink, receipt.hyperlink].map(describeLink);
                                    if (beforeLink !== fragment(body)) change = { kind:'presentation-text' };
                                }
                            }
                            native.kd();
                            results.push(receipt);
                        } else if (op.op === 'set_slide_notes') {
                            var noteBefore = notesRead(target.slide);
                            if (!noteBefore.supported) fail('UNSUPPORTED_NOTES');
                            if (noteBefore.text !== op.text) {
                                native.Nga(AscDFH.hod);
                                var shape = noteShape(target.slide) || addNotes(target.slide);
                                apply(shape, { op:'set_shape_text', text:op.text });
                                change = { kind:'presentation-notes', before:noteBefore.text, after:notesRead(target.slide).text };
                            }
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(target.slide.Ya) });
                        } else if (op.op === 'set_slide_layout') {
                            var layout = layoutFor(op.layoutId);
                            if (layout !== target.slide.Rs) {
                                var layoutBefore = target.slide.Rs.rg.name;
                                native.Nga(AscDFH.hod); setLayout(target.slide, layout);
                                change = { kind:'presentation-layout', before:layoutBefore, after:target.slide.Rs.rg.name };
                            }
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(target.slide.Ya), layoutId:op.layoutId });
                        } else if (op.op === 'set_slide_size') {
                            var nextSize = requestedSize(op);
                            if (!equal(nextSize, deckSize())) {
                                var beforeSize = resizeState();
                                native.Nga(AscDFH.hod); native.Dnh(nextSize[0], nextSize[1]);
                                try { fitSlideShapes(); }
                                catch (error) { restoreSize(beforeSize); throw error; }
                                change = { kind:'presentation-size', before:beforeSize.size, after:deckSize() };
                            }
                            results.push({ index:i, op:op.op, status:'applied', size:deckSize() });
                        } else if (op.op === 'set_theme_colors') {
                            var themes = activeThemes(), changedThemes = themes.filter(function (theme) { return theme.eg.NE.name !== op.scheme; });
                            if (changedThemes.length) {
                                var scheme = schemeFor(op.scheme);
                                observed.schemeNames = themes.map(function (theme) { return theme.eg.NE.name; });
                                observed.scheme = op.scheme;
                                native.Nga(AscDFH.hod);
                                changedThemes.forEach(function (theme) { theme.ugd(scheme.mb()); });
                                native.Le.forEach(function (slide) { slide.aTg(); });
                                change = { kind:'presentation-theme-colors' };
                            }
                            results.push({ index:i, op:op.op, status:'applied', scheme:op.scheme });
                        } else if (op.op === 'move_slide') {
                            var position = native.Le.indexOf(target.slide);
                            if (position !== op.toIndex) {
                                native.Nga(AscDFH.hod); native.o_g([position], op.toIndex);
                                native.Le.forEach(function (slide, index) { slide.rgh(index); });
                                change = { kind:'presentation-move-slide', fromIndex:position };
                            }
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(target.slide.Ya) });
                        } else if (op.op === 'duplicate_slide') {
                            // The native clone remaps shape/animation IDs and includes notes and comments.
                            native.Nga(AscDFH.hod);
                            var copy = target.slide.mb(), position = native.Le.indexOf(target.slide) + 1;
                            copy.uJe(position); native.Aod(position, copy);
                            native.Le.forEach(function (slide, index) { slide.rgh(index); }); native.kd();
                            change = { kind:'presentation-duplicate-slide', slideId:String(copy.Ya) };
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(copy.Ya) });
                        } else if (op.op === 'reorder_shape') {
                            if (op.toIndex >= target.slide.rg.Kc.length) fail('INVALID_SHAPE_INDEX');
                            noTiming(target.slide);
                            var position = target.slide.rg.Kc.indexOf(target.shape);
                            if (position !== op.toIndex) {
                                native.Nga(AscDFH.hod); reorder(target.slide, target.shape, op.toIndex);
                                change = { kind:'presentation-reorder-shape', fromIndex:position };
                            }
                            results.push({ index:i, op:op.op, status:'applied', shapeId:String(target.shape.Ya), slideId:String(target.slide.Ya), toIndex:op.toIndex });
                        } else if (op.op === 'duplicate_shape') {
                            if (!['shape','image','table'].includes(shapeKind(target.shape))) fail('UNSUPPORTED_DUPLICATE_SHAPE');
                            native.Nga(AscDFH.hod);
                            var copy = target.shape.Xn();
                            if (op.x !== undefined) copy.la.kb.Pj(op.x * 25.4 / 72);
                            if (op.y !== undefined) copy.la.kb.Qj(op.y * 25.4 / 72);
                            copy.Yd(target.slide); target.slide.sGb(undefined, copy); native.kd();
                            change = { kind:'presentation-insert-shape', shapeId:String(copy.Ya) };
                            results.push({ index:i, op:op.op, status:'applied', shapeId:String(copy.Ya), shapeIds:[String(copy.Ya)], slideId:String(target.slide.Ya) });
                        } else if (op.op === 'replace_slide_image' || op.op === 'set_shape_rotation') {
                            if (op.op === 'replace_slide_image' && shapeKind(target.shape) !== 'image') fail('TARGET_NOT_IMAGE');
                            if (op.op === 'set_shape_rotation' && (!target.shape.la || !target.shape.la.kb)) fail('UNSUPPORTED_ROTATION');
                            var angles = changedFields(Object.fromEntries(Object.keys(orientationFields).map(function (key) {
                                return [key, op[key]];
                            })), orientation(target.shape));
                            var keys = op.op === 'replace_slide_image' ? ['image'] : Object.keys(angles);
                            var fieldsBefore = nativeFields(target, keys);
                            observed.fields = fieldSummary(target, keys); observed.styleKeys = keys;
                            if (keys.length) {
                                native.Nga(AscDFH.hod);
                                if (op.op === 'replace_slide_image') {
                                    var fill = target.shape.zo.mb(); fill.qj = op.dataUrl; target.shape.U$(fill);
                                } else keys.forEach(function (key) {
                                    target.shape.la.kb[transformSetters[orientationFields[key]]](key === 'rotation' ? angles[key] * Math.PI / 180 : angles[key]);
                                });
                                native.kd();
                                var fieldsAfter = nativeFields(target, keys);
                                if (!equal(fieldsBefore, fieldsAfter)) change = { kind:'presentation-style' };
                            }
                            results.push(Object.assign({ index:i, op:op.op, status:'applied', shapeId:String(target.shape.Ya), slideId:String(target.slide.Ya),
                                imageHash:shapeKind(target.shape) === 'image' ? imageHash(target.shape) : undefined,
                                pixels:shapeKind(target.shape) === 'image' ? imagePixels(target.shape) : undefined }, orientation(target.shape)));
                        } else if (tableOps.includes(op.op) || op.op === 'set_shape_geometry' && shapeKind(target.shape) === 'table') {
                            var shape = target.shape, original = tableSnapshot(shape), gridBefore = tableChangeLabel(shape, op);
                            native.Nga(AscDFH.hod);
                            if (op.op === 'set_slide_table_cell' || op.op === 'set_slide_table_cell_format') {
                                var cell = tableCell(gridRows(shape.Mc), ...tablePoint(op.tableRange)).cell;
                                if (op.op === 'set_slide_table_cell') apply(cellBody(shape, cell), { op:'set_shape_text', text:op.text });
                                else observed.rangeText = formatCell(shape, cell, op);
                                native.kd();
                            } else if (op.op === 'set_shape_geometry') { apply(shape, op); native.kd(); }
                            else tableMutation(shape, op);
                            var updated = tableSnapshot(shape), gridAfter = tableChangeLabel(shape, op);
                            var label = { insert_slide_table_bands:'插入行列', delete_slide_table_bands:'删除行列', merge_slide_table_cells:'合并单元格',
                                split_slide_table_cell:'拆分单元格', set_slide_table_size:'表格尺寸', set_slide_table_cell:'单元格文字', set_slide_table_cell_format:'单元格格式', set_shape_geometry:'表格位置和尺寸' }[op.op];
                            if (!equal(original, updated)) change = { kind:'presentation-table-grid', label:label, before:gridBefore, after:gridAfter };
                            var afterExpected = tableExpected(shape);
                            results.push({ index:i, op:op.op, status:'applied', shapeId:String(shape.Ya), slideId:String(target.slide.Ya),
                                rangeText:observed.rangeText, tableExpected:afterExpected, rowCount:shape.Mc.aa.length, columnCount:shape.Mc.Ns.length,
                                ...(op.op === 'delete_slide_table_bands' ? deletion(/^[0-9]/.test(op.tableRange) ? 'slides.shapes.table.rows' : 'slides.shapes.table.columnWidths', op.tableRange) : {}) });
                        } else if (['insert_text_box', 'insert_shape', 'insert_slide_image', 'insert_slide_table', 'insert_slide_chart'].includes(op.op)) {
                            native.Nga(AscDFH.hod);
                            var line = op.shapeType === 'line';
                            var drawing = line ? { fg:createLine(target.slide, op) } : op.op === 'insert_slide_table' ? { fg:native.PMg(op.values[0].length, op.values.length, target.slide, native.ATa,
                                    op.width * 25.4 / 72, op.height * 25.4 / 72, op.x * 25.4 / 72, op.y * 25.4 / 72) }
                                : op.op === 'insert_slide_chart' ? Api.CreateChart({ column:'bar', line:'lineNormal', pie:'pie' }[op.chartType],
                                    op.series.map(function (series) { return series.values; }), op.series.map(function (series) { return series.name; }),
                                    op.categories, op.width * 12700, op.height * 12700, 2)
                                : op.op === 'insert_slide_image' ? Api.CreateImage(op.dataUrl, op.width * 12700, op.height * 12700)
                                : Api.CreateShape(op.op === 'insert_shape' ? op.shapeType : 'rect', op.width * 12700, op.height * 12700,
                                    makeFill(op.fill || 'none'), Api.CreateStroke((op.lineWidth || 0) * 12700, makeFill(op.lineColor || 'none')));
                            if (op.op === 'insert_slide_chart') {
                                // The native writer drops stock 3D wall styles. These charts are 2D.
                                if (drawing.fg.bI) {
                                    drawing.fg.bI.xte(null);
                                    drawing.fg.bI.yte(null);
                                }
                                // Use a stable OOXML overlap value for the clustered columns.
                                if (op.chartType === 'column') drawing.fg.Ma.oc.ge[0].iBa(0);
                            }
                            if (!line && op.op !== 'insert_slide_table') drawing.SetPosition(op.x * 12700, op.y * 12700);
                            if (op.op === 'insert_slide_table') op.values.forEach(function (row, rowIndex) { row.forEach(function (value, column) {
                                apply(cellBody(drawing.fg, drawing.fg.Mc.aa[rowIndex].aa[column]), { op:'set_shape_text', text:value });
                            }); });
                            if (op.op === 'insert_slide_table') {
                                drawing.fg.Mc.aa.forEach(function (row) {
                                    var height = op.height * 25.4 / 72 / op.values.length - rowInsets(row);
                                    if (height < 1) fail('TABLE_ROW_HEIGHT_TOO_SMALL');
                                    row.i7(height, window.Asc.dI);
                                });
                                drawing.fg.la.kb.mp(op.height * 25.4 / 72);
                            }
                            drawing.fg.Yd(target.slide); target.slide.sGb(undefined, drawing.fg);
                            if (op.op === 'insert_text_box' || op.op === 'insert_shape' && op.text !== undefined) apply(drawing.fg, Object.assign({}, op, { op:'set_shape_text' }));
                            native.kd();
                            // Freshly inserted shapes get temporary ids that the collaboration
                            // reconcile rewrites; undo anchors them by position instead.
                            change = { kind:'presentation-insert-shape', shapeId:String(drawing.fg.Ya),
                                slideIndex: native.Le.indexOf(target.slide), shapeIndex: target.slide.rg.Kc.indexOf(drawing.fg) };
                            results.push({ index:i, op:op.op, status:'applied', shapeId:String(drawing.fg.Ya), shapeIds:[String(drawing.fg.Ya)], slideId:String(target.slide.Ya),
                                pixels:op.op === 'insert_slide_image' ? imagePixels(drawing.fg) : undefined });
                        } else if (op.op === 'group_shapes' || op.op === 'ungroup_shapes') {
                            var grouped = op.op === 'group_shapes', group = changeGroup(target, grouped);
                            change = { kind:'presentation-group', grouped:grouped, count:group.memberIds.length };
                            results.push(Object.assign({ index:i, op:op.op, status:'applied', slideId:String(target.slide.Ya) }, group));
                        } else if (op.op === 'delete_shape') {
                            // Removing a drawing also rewrites animation references. Reject this implicit change on animated slides.
                            if (target.slide.timing) {
                                var clock = new AscCommon.JDb(); target.slide.timing.bvc(clock);
                                if (clock.pka() !== '+vsBAgAAAPr7') fail('DELETE_SHAPE_UNSUPPORTED_TIMING');
                            }
                            observed.removed = describeObject(target.shape);
                            observed.removedLabel = objectLabel(target.slide, target.shape);
                            native.Nga(AscDFH.hod); target.slide.o6a(target.shape.Ib());
                            change = { kind:'presentation-delete-shape' };
                            results.push({ index:i, op:op.op, status:'applied', ...deletion('slides.shapes', target.shape.Ya) });
                        } else if (op.op === 'set_shape_style' || op.op === 'set_slide_background') {
                            var styleKeys = target.shape ? shapeStyleKeys.filter(function (key) { return op[key] !== undefined; }) : ['background'];
                            var keys = Array.from(new Set(styleKeys.map(function (key) { return lineStyleKeys.includes(key) ? 'stroke' : key; })));
                            var fieldsBefore = nativeFields(target, keys);
                            observed.fields = fieldSummary(target, styleKeys); observed.styleKeys = styleKeys;
                            native.Nga(AscDFH.hod);
                            if (target.shape) styleEdit(target.shape, Object.assign({}, op));
                            else setBackground(target.slide, op);
                            var fieldsAfter = nativeFields(target, keys);
                            if (!equal(fieldsBefore, fieldsAfter)) change = { kind:target.shape ? 'presentation-style' : 'presentation-background' };
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(target.slide.Ya),
                                shapeId:target.shape ? String(target.shape.Ya) : undefined,
                                fillImageHash:op.fill?.kind === 'picture' ? mediaHash(op.mediaPath) : undefined });
                        } else if (op.op === 'set_slide_animation') {
                            var slide = target.slide, timingBefore = timingRecord(slide), previous = animationDetails(slide);
                            AscCommon.History.pv();
                            try { var timing = animationTiming(slide, op, target.shape, previous[op.animationIndex]); }
                            finally { AscCommon.History.St(); }
                            if (timing !== slide.timing) { native.Nga(AscDFH.hod); slide.xuc(timing); }
                            var timingAfter = timingRecord(slide), animations = animationDetails(slide);
                            if (timingBefore !== timingAfter) change = { kind:'presentation-animation' };
                            observed.animation = [previous, animations].map(function (entries) { return entries.map(function (entry) {
                                return entry.targets.map(function (target) { return target.name; }).join('、') + ' · ' + (entry.effect || 'unsupported');
                            }).join('；') || '［无动画］'; });
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(slide.Ya), animationsExpected:signature(timingBinary(slide)),
                                ...(op.animationAction === 'remove' ? deletion('slides.animations', op.animationIndex) : {}) });
                        } else if (op.op === 'set_slide_section') {
                            var sectionsBefore = sectionState(), sectionId = setSection(op), sectionsAfter = sectionState();
                            if (!equal(sectionsBefore, sectionsAfter)) change = { kind:'presentation-sections', before:sectionsBefore, after:sectionsAfter };
                            results.push({ index:i, op:op.op, status:'applied',
                                ...(op.sectionAction === 'remove' ? deletion('sections', op.sectionId) : { sectionId:sectionId }) });
                        } else if (op.op === 'set_slide_hidden' || slideCommentOps.includes(op.op)) {
                            var slide = target.slide, comment = target.comment;
                            var receipt = { index:i, op:op.op, status:'applied', slideId:String(slide.Ya) };
                            if (op.op === 'set_slide_hidden') {
                                var visible = slide.show !== false;
                                if (visible === op.hidden) {
                                    native.Nga(AscDFH.hod); showSlide(slide, !op.hidden);
                                    change = { kind:'presentation-visibility', before:visible, after:!op.hidden };
                                }
                                receipt.hidden = op.hidden;
                            } else {
                                if (comment && comment.qb.h0 !== op.commentText) fail('CONFLICT');
                                if (op.op === 'reply_slide_comment' && comment.qb.o4) fail('SLIDE_COMMENT_RESOLVED');
                                var commentBefore = comment ? commentState(comment) : null;
                                native.Nga(AscDFH.hod);
                                if (op.op === 'add_slide_comment') {
                                    var shape = target.shape, x = shape ? shape.x + shape.ab : 0, y = shape ? shape.y : 0;
                                    while (slide.b2.lW.some(function (entry) { return Math.abs(entry.x - x) < 0.1 && Math.abs(entry.y - y) < 0.1; })) {
                                        var offset = window.editor.Ea.Fd.esd(0) / 2; x += offset; y += offset;
                                    }
                                    comment = addSlideComment(slide, newCommentData(op.text), x, y);
                                } else if (op.op === 'delete_slide_comment') {
                                    slide.b2.v6b(comment.Ib(), true);
                                } else {
                                    var data = commentData(commentBefore.data);
                                    if (op.op === 'reply_slide_comment') data.WJ.push(newCommentData(op.text));
                                    else data.U$g(op.resolved);
                                    changeSlideComment(slide, comment, data);
                                }
                                var commentAfter = op.op === 'delete_slide_comment' ? null : commentState(comment);
                                if (!sameComment(commentBefore, commentAfter)) change = { kind:'presentation-comment', before:commentBefore, after:commentAfter };
                                if (commentAfter) receipt.commentId = String(comment.Ya);
                                else Object.assign(receipt, deletion('slides.comments', comment.Ya));
                            }
                            results.push(receipt);
                        } else if (op.op === 'set_slide_transition') {
                            var transitionBefore = transitionFields(target.slide), current = transitionRead(transitionBefore);
                            var effect = op.effect === undefined ? current.effect : op.effect;
                            if (effect === 'unsupported') fail('UNSUPPORTED_TRANSITION');
                            var variants = transitionEffects[effect].variants, variant = op.variant == null ? null
                                : variants.find(function (item) { return item[0] === op.variant; });
                            if (op.variant != null && !variant) fail('INVALID_TRANSITION_VARIANT');
                            var next = new window.Asc.CAscSlideTransition();
                            if (transitionBefore) Object.assign(next, transitionBefore); else next.azd();
                            next.jQ = transitionEffects[effect].type;
                            // A new effect starts from its first variant, as the editor's transition tab does.
                            if (variant) next.Yu = variant[1];
                            else if (effect !== current.effect) next.Yu = variants.length ? variants[0][1] : -1;
                            if (op.duration != null) next.nga = Math.round(op.duration * 1000);
                            if (op.advanceOnClick !== undefined) next.XTa = op.advanceOnClick;
                            if (op.advanceAfter != null) next.WTa = Math.round(op.advanceAfter * 1000);
                            if (op.autoAdvance !== undefined || op.advanceAfter !== undefined) next.VTa = op.autoAdvance ?? op.advanceAfter != null;
                            if (!equal(current, transitionRead(next))) {
                                native.Nga(AscDFH.hod); target.slide.lgc(next);
                                change = { kind:'presentation-transition', before:transitionBefore, after:transitionFields(target.slide) };
                            }
                            results.push({ index:i, op:op.op, status:'applied' });
                        } else if (op.op === 'delete_slide') {
                            var position = native.Le.indexOf(target.slide);
                            observed.removed = describePage(target.slide);
                            native.Nga(AscDFH.hod); native.Mfd(position);
                            native.Le.forEach(function (slide, index) { slide.rgh(index); });
                            native.kd(); native.pb.Kd.LX(Math.min(position, native.Le.length - 1));
                            change = { kind:'presentation-delete-slide', index:position };
                            results.push({ index:i, op:op.op, status:'applied', ...deletion('slides', target.slide.Ya) });
                        } else if (op.op === 'insert_slide') {
                            native.Nga(AscDFH.hod);
                            var inserted = insert(target, op);
                            native.kd();
                            change = { kind:'presentation-insert-slide', slideId:String(inserted.Ya), index: native.Le.indexOf(inserted) };
                            results.push({ index:i, op:op.op, status:'applied', slideId:String(inserted.Ya),
                                shapeIds:inserted.rg.Kc.map(function (shape) { return String(shape.Ya); }) });
                        } else {
                            before = state(target.shape);
                            native.Nga(AscDFH.hod);
                            var rangeText = apply(target.shape, op);
                            results.push({ index:i, op:op.op, status:'applied', shapeId:String(target.shape.Ya),
                                slideId:String(target.slide.Ya), rangeText:rangeText });
                        }
                    } catch (error) {
                        var rawCode = String(error.message || error), knownMessage = operationMessage(op && op.op, rawCode);
                        var code = knownMessage.startsWith('重新读取当前状态后检查操作参数（') ? 'INTERNAL_ERROR' : rawCode;
                        var failure = { index:i, op:op && op.op, status:'failed', code:code, message:code === 'INTERNAL_ERROR' ? '编辑未应用。请报告此问题。' : operationMessage(op && op.op, code) };
                        if (code === 'INTERNAL_ERROR') failure.debug = String(error.message || error);
                        results.push(failure);
                    }
                    if (before) {
                        var after = state(target.shape);
                        if (op.op === 'set_shape_geometry') {
                            var keys = ['x', 'y', 'width', 'height'].filter(function (key) { return op[key] !== undefined; });
                            if (!equal(before.geometry, after.geometry)) change = { kind:'presentation-geometry', before:before.geometry, after:after.geometry, keys:keys };
                        } else if (!equal(before, after)) {
                            change = { kind:'presentation-text', before:before, after:after };
                        }
                    }
                    if (results[i].status === 'applied' && (op.op === 'set_theme_fonts' ? Object.keys(themeFontFields) : fontKeys)
                            .some(function (key) { return op[key] !== undefined && !installedFont(op[key]); }))
                        results[i].fontNotice = '未安装字体已按名称保存，装有该字体的设备按原字体显示。';
                    if (results[i].status === 'applied') {
                        if (knownFonts && change) authoredFonts().forEach(function (name) { knownFonts.add(name); });
                        if (entry.updated !== undefined) results[i].expectedBasis = 'batch-update';
                        if (change && targetPresent(target)) {
                            var latest = entry.read();
                            if (latest !== entry.base) {
                                entry.updated = latest;
                                results[i].expectedAfter = latest;
                            } else entry.updated = undefined;
                        }
                    }
                    if (change) {
                        if (results[i].status === 'applied') collectUndoEntry(i, op, change, target);
                        var summary = changeSummary(change, target, observed);
                        if (summary) changes.push(summary);
                    }
                    if (results[i].status === 'failed') {
                        for (var j = i + 1; j < request.ops.length; j++) results.push({ index: j, op: request.ops[j] && request.ops[j].op, status: 'skipped' });
                        break;
                    }
                }
                native.kd(); native.NEa();
                response.result = { results: results, applied: results.filter(function (r) { return r.status === 'applied'; }).length,
                    complete: results.every(function (r) { return r.status === 'applied'; }), persistence: 'live-session',
                    document:readOnly(), changes:finishChanges(changes) };
                var undoPayload = buildPresentationUndo(undoEntries || []);
                // No-diff batches stay recordless so the round keeps reporting "no undo records".
                if (undoPayload.restores.length || undoPayload.inverses.length || undoPayload.blockers.length) response.result.undo = undoPayload;
                });
                } catch (error) { response.error = String(error.message || error); send(); }
            }
            function uploadStyleImages(continuation) {
                var ops = request.ops.filter(function (op) { return ['insert_master_image','replace_master_image'].includes(op.op) || op.fill?.kind === 'picture'; });
                var images = ops.map(function (op) {
                    return request.imageKeys[op.dataUrl] || { dataUrl:op.dataUrl,
                        hash:sha256(Array.from(window.atob(op.dataUrl.split(',')[1]), function (character) { return character.charCodeAt(0); })) };
                });
                uploadMedia(images, function (paths) {
                    ops.forEach(function (op, index) { op.mediaPath = paths[index]; });
                    continuation();
                });
            }
            // SetFontFamily returns false while a registered font is still loading.
            var fontsToLoad = Array.from(fonts, function (name) { return { name:name }; });
            if (AscCommon.QJ.Snb(fontsToLoad)) {
                if (AscCommon.QJ.Ltg() || Api.Bpa !== undefined)
                    fail('CONFLICT_OR_BUSY\nDBG6 fonts ltg=' + AscCommon.QJ.Ltg() + ' bpa=' + (Api.Bpa !== undefined));
                // QCe ends the SDK loading action before invoking this continuation.
                Api.Bpa = function () { uploadStyleImages(execute); };
                AscCommon.QJ.nOa(fontsToLoad);
            } else uploadStyleImages(execute);
            return;
        } else fail('UNKNOWN_ACTION');
    } catch (error) { response.error = String(error.message || error); }
    send();
};
