"""Fixed-artifact checks for the deployed spreadsheet native replay patch."""

import hashlib
from pathlib import Path
import unittest
import subprocess

from patch_sdk import BASE_SHA256, PATCHED_SHA256, BEFORE, AFTER, ROWS_BEFORE, ROWS_AFTER, TEXT_TYPE_BEFORE, TEXT_TYPE_AFTER, FONT_PATCHES, PAGE_PATCHES, ALIGNMENT_PATCHES, BORDER_PATCHES, patched_cell_sdk


class SpreadsheetSdkPatchTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = (Path(__file__).resolve().parents[2] /
                      "WebRoot/web/static/office-editor/sdkjs/cell/sdk-all.js").read_bytes()

    def test_exact_artifact_and_idempotence(self):
        self.assertEqual(hashlib.sha256(self.source).hexdigest(), BASE_SHA256)
        patched = patched_cell_sdk(self.source)
        self.assertEqual(hashlib.sha256(patched).hexdigest(), PATCHED_SHA256)
        self.assertEqual(patched_cell_sdk(patched), patched)
        self.assertEqual(patched.count(AFTER), 1)
        self.assertEqual(patched.count(ROWS_AFTER), 1)
        self.assertEqual(patched.count(TEXT_TYPE_AFTER), 1)
        self.assertNotIn(BEFORE, patched)
        self.assertNotIn(ROWS_BEFORE, patched)
        restored = patched.replace(AFTER, BEFORE).replace(ROWS_AFTER, ROWS_BEFORE).replace(TEXT_TYPE_AFTER, TEXT_TYPE_BEFORE)
        for before, after in FONT_PATCHES + PAGE_PATCHES + ALIGNMENT_PATCHES + BORDER_PATCHES:
            self.assertEqual(patched.count(after), 1)
            restored = restored.replace(after, before)
        self.assertEqual(restored, self.source)

    def test_unknown_or_partial_patch_is_rejected(self):
        for content in [self.source + b"\n", self.source.replace(BEFORE, AFTER),
                        self.source.replace(ROWS_BEFORE, ROWS_AFTER)]:
            with self.assertRaisesRegex(ValueError, "does not match"):
                patched_cell_sdk(content)

    def test_alignment_metadata_survives_binary_clone_and_history(self):
        patched = patched_cell_sdk(self.source).decode()
        start = patched.index('function zc(Lb){null==Lb')
        constructor = patched[start:patched.index('function zb(){this.Bv=',start)]
        start = patched.index('zc.prototype.Nd={Lz:0')
        methods = patched[start:patched.index('zc.prototype.We=',start)]
        start = patched.index('this.LSd=function')
        reader = patched[start:patched.index(';this.Trf=',start)+1]
        start = patched.index('this.e1d=function')
        writer = patched[start:patched.index(';this.E1d=',start)+1]
        subprocess.run(['node','-e',
            'const assert=require("node:assert/strict");const ac={oGc:{},jf:{Lz:null}},AscCommon={vw:10,jU:11,Rq:12,vF:13,a6d:14};'
            'const ke={Bb:0,Cb:1},Lc={bNb:0,csa:1,VS:4,iYd:5,l_d:6,nQb:7,gvb:8},Ud={Ge:1,zh:4};'
            'const Asc={aH:{uab:3,Z9a:4}},$d={wPg:1};'+constructor+methods+
            'const calls=[],subject={stream:{lb:()=>2,$d:()=>2},memory:{ra:v=>calls.push(v),$a:v=>calls.push(v),jb:v=>calls.push(v)}};'
            '(function(){'+reader+writer+'}).call(subject);'
            'let value=new zc();subject.LSd(0,value);subject.LSd(3,value);assert.equal(value.docsysHorizontal,2);'
            'assert.equal(value.docsysReadingOrder,2);assert.equal(value.clone().docsysHorizontal,2);'
            'value.docsysApplyAlignment=false;assert.equal(value.clone().docsysApplyAlignment,false);'
            'const override=value.clone();override.docsysApplyAlignment=true;assert.ok(!value.isEqual(override));'
            'assert.notEqual(value.BI(),override.BI());assert.equal(value.F0c(override).docsysApplyAlignment,false);'
            'const copy=value.clone();assert.ok(value.isEqual(copy));copy.docsysHorizontal=3;assert.ok(!value.isEqual(copy));assert.notEqual(value.BI(),copy.BI());'
            'const history=new zc();for(const key of Object.keys(value.Nd))history.setProperty(value.Nd[key],value.wK(value.Nd[key]));assert.ok(value.isEqual(history));'
            'subject.e1d(value);assert.deepEqual(calls.slice(0,6),[3,4,2,0,1,2]);'
            'const direct=new zc();direct.CY(AscCommon.Rq);assert.equal(direct.merge(value).docsysHorizontal,null);'
            'assert.equal(value.clone().merge(new zc()).docsysReadingOrder,2);'],check=True)

    def test_distributed_last_line_is_not_justified_last_line(self):
        patched=patched_cell_sdk(self.source).decode()
        start=patched.index('function db(){if(Cb!==AscCommon.jU||Ab===Ob.lines.length-1')
        method=patched[start:patched.index('function mb(',start)]
        subprocess.run(['node','-e','const assert=require("node:assert/strict");const AscCommon={jU:1};'
            'let Cb=1,Ab=0,Wa=100,Ib={PEb:0,end:2,Izd:40},Ob={lines:[{}],flags:{docsysDistributed:false},lHa:[{wLg:true},{wLg:false},{wLg:true}],ywa:[10,10,20]};'
            +method+'assert.equal(db(),0);Ob.flags.docsysDistributed=true;assert.equal(db(),30);'
            'Cb=2;assert.equal(db(),0);'],check=True)

    def test_fill_layout_preserves_source_and_repeats_whole_values(self):
        patched=patched_cell_sdk(self.source).decode()
        start=patched.index('if(this.flags&&this.flags.docsysFill&&Number.isFinite(bb)')
        code=patched[start:patched.index('return this.iQg()};Ga.prototype.ybh=',start)]
        subprocess.run(['node','-e','const assert=require("node:assert/strict");'
            'function repeat(text,width,available,enabled=true){const original={text};const p={color:"red",clone(){return {...this}}};'
            'const value={flags:{docsysFill:enabled},U8:text,ywa:Array.from(text,()=>width/text.length),lHa:[p],lines:[1],xBe(){return width}};'
            '(function(bb){'+code+'}).call(value,available);return {value,original,p}}'
            'let r=repeat("AB ",12,50);assert.equal(r.value.U8,"AB AB AB AB ");assert.equal(r.original.text,"AB ");'
            'assert.equal(r.value.ywa.length,12);assert.notEqual(r.value.lHa[3],r.p);assert.equal(r.value.lHa[3].color,"red");'
            'assert.equal(repeat("12",8,24).value.U8,"121212");assert.equal(repeat("Long",40,10).value.U8,"Long");'
            'assert.equal(repeat("x",0,100).value.U8,"x");assert.equal(repeat("x",10,100,false).value.U8,"x");'],check=True)
        self.assertIn('Bd=Xb.docsysFill||Db||Xb.Inb||Xb.xAc?{maxWidth:',patched)


    def test_center_range_stops_at_real_boundaries(self):
        patched=patched_cell_sdk(self.source).decode()
        start=patched.index('if($d===AscCommon.a6d&&!ed&&!Xb.ktg())')
        code=patched[start:patched.index('Db=this.mEh(lc,rc);Db.state=',start)]
        subprocess.run(['node','-e','const assert=require("node:assert/strict");const AscCommon={a6d:5};'
            'function span(block){let $d=5,ed=0,Xb={ktg:()=>false},lc=0,rc=0,Bd={};'
            'const cells=Array.from({length:5},()=>({Tka:()=>true,$K:()=>false,uCa:()=>null,JHa:()=>({Lz:5})}));'
            'cells[4].JHa=()=>({Lz:1});if(block)block(cells);'
            '(function(){'+code+'}).call({yv:5,fUa:i=>cells[i],io:i=>[0,120,200,280,360,440][i]});return Bd}'
            'assert.deepEqual(span(),{xZg:0,X0g:3,maxWidth:360});'
            'assert.equal(span(c=>c[2].Tka=()=>false).X0g,1);assert.equal(span(c=>c[1].$K=()=>true).X0g,0);'
            'assert.equal(span(c=>c[1].uCa=()=>({})).X0g,0);assert.equal(span(c=>c[1].JHa=()=>({Lz:1})).X0g,0);'],check=True)

    def test_page_size_presence_follows_explicit_changes(self):
        patched = patched_cell_sdk(self.source).decode()
        start = patched.index('rc.prototype.l4b=function')
        setters = patched[start:patched.index(';rc.prototype.vmb=',start)+1]
        start = patched.index('rc.prototype.clone=function')
        clone = patched[start:patched.index(';rc.prototype.NRb=',start)+1]
        start = patched.index('this.jNf=function')
        writer = patched[start:patched.index(';this.ANf=',start)+1]
        subprocess.run(['node','-e',
            'const assert=require("node:assert/strict");function rc(){};const bd={dj:()=>false};' + setters + clone +
            'const rows=[],vc={ejg:(w,h)=>({id:w===210?9:1})},ac={WQd:1},Ud={Ge:1};'
            'const memory={ra:v=>rows.push(v)},subject={memory};(function(){' + writer + '}).call(subject);'
            'const p=new rc();p.width=210;p.height=297;p.NRb=()=>null;p.Nla=function(){return this.width};p.Lla=function(){return this.height};p.docsysPaperSizeMissing=true;'
            'subject.jNf(p);assert.deepEqual(rows,[]);assert.equal(p.clone().docsysPaperSizeMissing,true);'
            'p.l4b(210);subject.jNf(p);assert.deepEqual(rows,[1,1,9]);'
            'rows.length=0;p.docsysPaperSizeMissing=true;p.YHb(279.4);p.l4b(215.9);subject.jNf(p);assert.deepEqual(rows,[1,1,1]);'],check=True)


if __name__ == "__main__":
    unittest.main()
