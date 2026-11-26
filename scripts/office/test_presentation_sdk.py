"""Verify the pinned presentation patch and stable table-height serialization."""
import hashlib
from pathlib import Path
import subprocess
import unittest

from build_backend import patched_presentation_sdk, PATCHED_PRESENTATION_SDK_SHA256


class PresentationSdkPatchTest(unittest.TestCase):
    def test_artifact_and_row_roundtrip(self):
        source = (Path(__file__).resolve().parents[2] /
                  'WebRoot/web/static/office-editor/sdkjs/slide/sdk-all.js').read_bytes()
        patched = patched_presentation_sdk(source)
        self.assertEqual(hashlib.sha256(patched).hexdigest(), PATCHED_PRESENTATION_SDK_SHA256)
        self.assertEqual(patched_presentation_sdk(patched), patched)
        self.assertEqual(patched.count(b'Math.round(36E3*(qb.fa.od.qa+Sc+Mb+Yc/2+Id/2))'), 1)
        self.assertNotIn(b'36E3*(qb.fa.od.qa+Sc+Mb+Yc/2+Id/2)>>0', patched)
        self.assertIn(b'Mb===36000?Math.round(ub*Mb):ub*Mb>>0', patched)
        self.assertIn(b'Re.prototype.LV=function(c){if(this.Nb)this.Nb=this.Nb.La();', patched)
        start = patched.index(b'ny.prototype.Yj=function')
        render = patched[start:patched.index(b';ny.prototype.La=', start) + 1].decode()
        minimal = (Path(__file__).resolve().parents[2] / 'WebRoot/web/static/office-editor/sdkjs/slide/sdk-all-min.js').read_text()
        start = minimal.index('Ha.AscCommon.cab=function')
        counter = minimal[start:minimal.index(';Ha.AscCommon.tpa=', start) + 1]
        subprocess.run(['node', '-e',
            'const assert=require("node:assert/strict");const Asc={tf:{ZKb:8450}},Ha={AscCommon:{}},AscCommon=Ha.AscCommon;'
            + counter + 'function ny(){};'
            'const Gw=101,IH=0,sI=1,Go=2,AG=3,di=4,yG=5,$G=10,rH=11,HE=12,wH=13,OI=29,QG=30,Aj=31,aH=32,bH=33,cH=34,bt=100;'
            + render +
            'for(const [n,expected] of [[1,"一"],[3,"三"],[10,"十"],[11,"十一"],[20,"二十"],[101,"一百零一"],[1000,"一千"]]){'
            'for(const type of [17,18]){const b=new ny();b.VP=type;try{b.Yj({},null,n,null)}catch(e){if(!(e instanceof TypeError))throw e;}'
            'assert.equal(b.sBb,expected+(type===17?".":""));}}'], check=True)
        start = patched.index(b'Re.prototype.LV=function(c)')
        resolver = patched[start:patched.index(b';Re.prototype.Sra=', start) + 1].decode()
        subprocess.run(['node', '-e',
            'const assert=require("node:assert/strict");const Da=undefined;function Re(){};'
            + resolver +
            'const shared={Fa:"+mj-lt",Na:-1};const direct={Af:shared,La(){return {...this,Af:{...this.Af}}}};'
            'const raw=new Re();raw.Nb=direct;raw.hf=shared;raw.LV({hX:()=>"Calibri"});'
            'assert.equal(direct.Af.Fa,"+mj-lt");assert.equal(shared.Fa,"+mj-lt");'
            'assert.equal(raw.Nb.Af.Fa,"Calibri");assert.equal(raw.hf.Fa,"Calibri");'], check=True)
        subprocess.run(['node', '-e',
            'const assert=require("node:assert/strict");'
            'assert.equal(660399.9999999999>>0,660399);'
            'assert.equal(Math.round(660399.9999999999),660400);'
            'for(const start of [431800,431801,660400,660401,914400,-431800]){'
            'let saved=start;for(let n=0;n<20;n++)saved=Math.round(36000*(saved/36000));'
            'assert.equal(saved,start);}'
            'assert.equal(Math.round(36000*(660402/36000)),660402);'], check=True)
        with self.assertRaises(ValueError):
            patched_presentation_sdk(source + b' ')


if __name__ == '__main__':
    unittest.main()
