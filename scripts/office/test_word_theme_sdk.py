"""Pinned Word theme font serialization hooks, without changing the source SDK."""
import hashlib
from pathlib import Path
import subprocess
import unittest
from patch_word_sdk import BASE_SHA256, PATCHED_SHA256, REPLACEMENTS, patched_word_sdk

class WordThemePatchTest(unittest.TestCase):
    def test_missing_default_keeps_authored_normal(self):
        select = next(after for before, after in REPLACEMENTS if before.startswith('"normal"=='))
        create = next(after for before, after in REPLACEMENTS if before.startswith('null==$a.Ia'))
        subprocess.run(['node', '-e',
            'const assert=require("node:assert/strict");'
            'let Va="normal",Za="authored",Ma={$0a:false},kb;'+select+
            'assert.equal(kb,undefined);Ma.$0a=true;'+select+
            'assert.equal(kb,"authored");kb=undefined;'
            'let $a={Ia:null},Ia,Ql=1;'
            'let Sa={cf:{authored:{Fa:"Normal"},existing:{Fa:"Default Normal"}},ia(s){this.cf.generated=s;return "generated"}};'
            'function Bg(name){this.Fa=name;this.qLb=()=>{}};'+create+
            'assert.equal($a.Ia,"generated");assert.equal(Sa.cf.authored.Fa,"Normal");'
            'assert.equal(Sa.cf.generated.Fa,"Default Default Normal");'], check=True)

    def test_undo_bookmark_does_not_weaken_paste(self):
        source = (Path(__file__).resolve().parents[2] / 'WebRoot/web/static/office-editor/sdkjs/word/sdk-all.js').read_bytes()
        patched = patched_word_sdk(source).decode()
        start = patched.index('function TA(')
        code = patched[start:patched.index('function Gx(', start)]
        subprocess.run(['node', '-e', 'const assert=require("node:assert/strict");const Da=undefined;'
            'function Ah(start,id,name){this.name=name};'+code+
            'function run(restore,existing){let entries=[],state={rY:true,docsysRestoreBookmarks:restore,L8d:{},Pdb:{},mO:{vv:{FX(){return existing?{}:null}}}};'
            'TA(1,{Va(n,cb){state.L8d.H1=5;state.L8d.iG="Budget"}},state,{Sza(){return {}},G8(x){entries.push(x)}});return entries.length}'
            'assert.equal(run(false,true),0);assert.equal(run(false,false),1);assert.equal(run(true,true),1);'],check=True)

    def test_exact_patch_and_script_font_writer(self):
        source = (Path(__file__).resolve().parents[2] / 'WebRoot/web/static/office-editor/sdkjs/word/sdk-all.js').read_bytes()
        self.assertEqual(hashlib.sha256(source).hexdigest(), BASE_SHA256)
        patched = patched_word_sdk(source)
        self.assertEqual(hashlib.sha256(patched).hexdigest(), PATCHED_SHA256)
        self.assertEqual(patched_word_sdk(patched), patched)
        restored = patched
        for before, after in reversed(REPLACEMENTS):
            self.assertEqual(restored.count(after.encode()), 1)
            restored = restored.replace(after.encode(), before.encode())
        self.assertEqual(restored, source)
        start = patched.index(b'this.L1d=function')
        writer = patched[start:patched.index(b';this.nLf=', start)].decode()
        subprocess.run(['node', '-e',
            'const assert=require("node:assert/strict");const Ia=250,Pa=251,calls=[];'
            'const Ja={rm(){},le(x){calls.push(["record",x])},bo(x){calls.push(["count",x])},'
            'Lc(){},Ds(k,v){calls.push([k,v])},xe(){}};' + writer + ';'
            'this.L1d({cI:"Arial",lX:"",h1:"",docsysScriptFonts:[{script:"Hans",typeface:"宋体"},{script:"Arab",typeface:"Arial"}]});'
            'assert.deepEqual(calls,[["record",3],["count",2],["record",0],[0,"Hans"],[1,"宋体"],["record",0],[0,"Arab"],[1,"Arial"]]);'], check=True)
        with self.assertRaises(ValueError):
            patched_word_sdk(source + b' ')

if __name__ == '__main__':
    unittest.main()
