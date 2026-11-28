import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import vm from 'node:vm';
import { createHash } from 'node:crypto';

const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js', import.meta.url), 'utf8');
const font = 'Droid Sans Fallback';
const plain = value => JSON.parse(JSON.stringify(value));

function editor(loaded = true, nativeFill = null) {
    const events = [], timers = [], replies = [];
    let loadCallback;
    const raw = { hf: { Fa: 'WenQuanYi Zen Hei' }, yc(memory) { memory.value = this.hf.Fa; },
        La() { return { ...this, hf:{ ...this.hf } }; } };
    const run = { GetClassType: () => 'run', qf: { aa: [], fa: raw, oh: () => raw, tn: () => 'Title' } };
    const paragraph = {
        Ia: { Un: false, vd() {}, tn: () => 'Title', fa: { ...raw, dc:{}, Zb:{} }, ib: { qa: raw, py(value) { this.qa = value; } }, ym: () => ({ Fb:{} }), Ni: () => null },
        GetClassType: () => 'paragraph', GetElementsCount: () => 1, GetElement: () => run,
        GetAllDrawingObjects: () => [], GetParaPr: () => ({ GetJc: () => 'left' }),
        SetFontFamily(name) {
            events.push('setter');
            assert.equal(loaded, true, 'The font must finish loading before the setter');
            raw.hf.Fa = name;
            return this;
        }
    };
    const body = { GetElementsCount: () => 1, GetElement: () => paragraph };
    const lock = { ea: 0, gJ(value) { this.ea = value; } };
    const shape = { Sp:() => ({}), At:() => ({ anchor:4, wrap:1, Pw:2.54, mx:2.54, ox:1.27, Gx:1.27 }), Ya: 'shape-1', Yc: { content: body }, cg: lock,
        la:{ kb:{ Ok:0, Yk:0, ab:100, bb:20 }, vb:nativeFill, Ig:null },
        Ib: () => 'shape-1', LHa: () => ({ id: 1, name: 'Title' }), Yb: () => 1 };
    const master = { Ya:'master-1', rg:{ name:'', Kc:[] }, CF: [],
        gq: { name:'Default', eg: { NE: { name:'Default', yc() {} }, bn:{ nX:{}, mJ:{}, sG:{} } } } };
    const layout = { Ya:'layout-1', ns:master, rg:{ name:'Blank', Kc:[] } };
    master.CF.push(layout);
    const slide = { Sp:() => ({}), Ya: 'slide-1', rg: { Kc: [shape] }, Rs:layout, b2:{ lW:[] },
        Yna: { cg: { ea: 0 }, Ib: () => 'slide-1' } };
    const native = { Le: [slide], QM:[master], vL: () => true, YA: () => 254, xC: () => 190.5,
        aDa(mapping) { events.push({ remapped:plain(mapping), receiver:this === native }); },
        et: () => ({ 'WenQuanYi Zen Hei':true }), Nga() { events.push('history'); }, kd() {}, NEa() {} };
    const held = {};
    const Api = {
        GetPresentation: () => ({ $D: native, GetSlideByIndex: () => ({ Slide: slide }) }),
        Epd: value => value,
        pl: { qM: true, lm: { pM: held }, m4b(blocks, callback) {
            events.push('lock');
            assert.equal(loaded, true, 'Loading must finish before requesting a lock');
            assert.equal(blocks[0].objId, shape.Ya);
            held[shape.Ya] = { state: 2 };
            callback({ lock: true });
        } },
        fUc(callback) { events.push('repaint'); callback(); }
    };
    const AscCommon = {
        Mg: { XJ:false }, History: { pv() {}, St() {} }, JIb:[],
        Rva: 0, Gba: 1, Gd: { Wra: () => false, ilb() {} },
        TM: function () { this.pka = () => this.value; },
        JDb: function () {
            this.le = this.xe = () => {};
            this.C2d = () => { this.value = raw.hf.Fa; };
            this.q2d = this.r2d = this.s2d = () => { this.value = 'slide'; };
            this.tQb = () => { this.value = 'shape:' + raw.hf.Fa; };
            this.pka = () => this.value;
        },
        QJ: {
            Ltg: () => false,
            Snb(fonts) {
                events.push('check');
                for (const item of fonts) assert.equal(item.name, font);
                return fonts.length > 0 && !loaded;
            },
            nOa(fonts, _action, callback) {
                events.push('load');
                assert.deepEqual(plain(fonts).map(item => item.name), [font]);
                assert.equal(callback, undefined, 'Keep the SDK completion path that releases loading state');
                assert.equal(typeof Api.Bpa, 'function');
                loadCallback = () => { events.push('load-end'); Api.Bpa(); Api.Bpa = undefined; };
            }
        }
    };
    const Asc = { scope: {} };
    const window = { docsysAI: {}, Asc: { c_oAscFill: { FILL_TYPE_NOFILL:2, FILL_TYPE_SOLID:3 }, c_oAscColor: { COLOR_TYPE_SRGB:1, COLOR_TYPE_SCHEME:2, COLOR_TYPE_SYS:3 } }, TextEncoder, atob, location: { origin: 'http://127.0.0.1:8102' },
        setTimeout: callback => timers.push(callback),
        document: { querySelectorAll: () => [{ src: '/sdkjs-plugins/docsys-ai/index.html',
            contentWindow: { postMessage: response => replies.push(plain(response)) } }] } };
    vm.runInNewContext(source, { window, Asc, Api, AscCommon, AscDFH: { hod: 1, Tp:1, Kz:2 },
        AscCommonWord: { bof: { prototype: { ea: 2 } }, cof: { prototype: { ea: 1 } } },
        AscFormat: { ima:2, kra:1, v7b:3, J7b:class {}, NXb:1 },
        AscFonts: { Xxb: { 'WenQuanYi Zen Hei': 1, [font]: 0 } } });
    return {
        events, replies, shape, slide, native,
        command(request) {
            Asc.scope.requestId = String(replies.length);
            Asc.scope.request = encodeURIComponent(JSON.stringify(request));
            window.docsysAI.presentationCommand();
        },
        flush() { while (timers.length) timers.shift()(); },
        finishLoading() {
            assert.equal(typeof loadCallback, 'function', 'A cold font must schedule SDK loading');
            events.push('loaded');
            loaded = true;
            loadCallback();
        }
    };
}

function edit(target, name) {
    target.command({ action: 'read' });
    const read = target.replies.pop().result;
    const shape = read.slides[0].shapes[0];
    target.command({ action: 'exec', ops: [{ op: 'set_shape_text_format',
        slide: 0, shapeId: shape.id, expected: shape.expected, font: name }] });
}

const read = editor(false);
read.command({ action: 'read' });
assert.equal(read.replies[0].error, undefined);
assert.deepEqual(read.replies[0].result.fonts, [font, 'WenQuanYi Zen Hei']);
assert.deepEqual(read.events, [], 'Reading fonts must not load fonts or edit');
const remap = read.native.aDa;
read.native.aDa({ 'image1.png':'image1.png' });
assert.deepEqual(read.events, [], 'SDK repaint after autosave must not write an identity image mapping');
read.native.aDa({ 'image1.png':'image1.png', 'image2.png':'media/image2.png' });
assert.deepEqual(read.events, [{ remapped:{ 'image2.png':'media/image2.png' }, receiver:true }],
    'Real remapping must retain the native implementation and receiver');
read.command({ action:'read' });
assert.equal(read.native.aDa, remap, 'Repeated commands must not stack image mapping wrappers');

const unavailable = editor();
edit(unavailable, '微软雅黑');
unavailable.flush();
assert.equal(unavailable.replies.length, 1);
assert.equal(unavailable.replies[0].result.applied, 0);
assert.equal(unavailable.replies[0].result.results[0].code, 'FONT_NOT_AVAILABLE');
assert.ok(!unavailable.events.some(event => ['setter', 'history', 'load'].includes(event)),
    'A missing document font must be rejected before loading or mutation');

const cold = editor(false);
edit(cold, font);
cold.flush();
assert.deepEqual(cold.events, ['check', 'load']);
assert.equal(cold.replies.length, 0, 'No success receipt before the SDK load callback');
cold.finishLoading();
cold.flush();
assert.deepEqual(cold.events, ['check', 'load', 'loaded', 'load-end', 'lock', 'history', 'setter', 'repaint']);
assert.equal(cold.replies[0].result.applied, 1);
assert.equal(cold.replies[0].result.complete, true);

const warm = editor();
edit(warm, font);
warm.flush();
assert.deepEqual(warm.events, ['check', 'lock', 'history', 'setter', 'repaint']);
assert.equal(warm.replies[0].result.applied, 1);
assert.equal(warm.replies[0].result.complete, true);

const solid = { fill: { type:3, color:{ color:{ type:1, RGBA:{R:17,G:170,B:51}, mb() { return this; }, wf() {} }, RGBA:{R:0,G:0,B:0}, Be:{Be:[]} } } };
const colors = editor(true, solid);
colors.command({ action:'read' });
assert.equal(colors.replies.at(-1).result.slides[0].shapes[0].style.fill, '#11aa33', 'Read native RGB rather than the uncomputed black cache');
solid.fill.color.Be.Be.push({ name:'tint', val:50000 });
colors.command({ action:'read' });
assert.equal(colors.replies.at(-1).result.slides[0].shapes[0].style.fill, null, 'Do not misreport modified colors as plain RGB');

const rotated=editor();rotated.shape.la.kb.ke=Math.PI/4;
rotated.command({action:'read'});
assert.equal(rotated.replies.at(-1).result.slides[0].shapes[0].rotation,45);
const image=editor(), bytes=Buffer.from('original image bytes');
image.shape.Yb=()=>2;image.shape.zo={qj:'data:image/png;base64,'+bytes.toString('base64')};
image.command({action:'read'});
assert.equal(image.replies.at(-1).result.slides[0].shapes[0].imageHash,createHash('sha256').update(bytes).digest('hex'));
// The tool schema owns angle bounds; the plugin rejects a rotation with no orientation fields.
for (const [operation, code] of [
    [{op:'set_shape_rotation'}, 'INVALID_ROTATION'],
    [{op:'reorder_shape',toIndex:1.5}, 'INVALID_SHAPE_INDEX'],
    [{op:'duplicate_shape',x:'10'}, 'INVALID_GEOMETRY'],
    [{op:'insert_slide_table',values:[['A'],['B','C']],x:0,y:0,width:100,height:60}, 'INVALID_TABLE_VALUES'],
    [{op:'insert_slide_table',values:Array.from({length:21},()=>Array(20).fill('')),x:0,y:0,width:100,height:60}, 'INVALID_TABLE_VALUES'],
    [{op:'replace_slide_image',dataUrl:'https://example.invalid/image.png'}, 'INVALID_IMAGE']
]) {
    const target = editor();
    target.command({action:'exec',ops:[operation]});
    target.flush();
    assert.ok(!target.events.includes('history')&&!target.events.includes('lock'),'Invalid operations must not take locks or write native history');
    assert.equal(target.replies.length, 1, operation.op);
    const { result, error } = target.replies[0];
    assert.equal(error, undefined, operation.op);
    assert.equal(result.complete, false, operation.op);
    assert.equal(result.applied, 0, operation.op);
    assert.equal(result.results.length, 1, operation.op);
    const [failure] = result.results;
    assert.equal(failure.op, operation.op);
    assert.equal(failure.status, 'failed', operation.op);
    assert.equal(failure.code, code, operation.op);
    assert.ok(failure.message.trim(), operation.op);
}
console.log(JSON.stringify({ passed: true, cases: 13, scope: 'PRESENTATION_FONTS_STYLE_V2_READ_AND_VALIDATION_VM_WITHOUT_EDITOR' }));
