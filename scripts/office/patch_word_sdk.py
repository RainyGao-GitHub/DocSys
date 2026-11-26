#!/usr/bin/env python3
"""Preserve imported settings and theme definitions in the pinned Word SDK."""

import argparse
import hashlib
from pathlib import Path

BASE_SHA256 = "375637fbd30dd7d7c02f01851efbb076f87ae369fbebb280407632b56c52e573"
PATCHED_SHA256 = "9ece9e0d956c99764581366e338ac0a5a890580520583e6234bacedb1ecbe742"
WRITER = (
    'this.rKf=function(){var h=this,Ea=!1===this.ho.sqc?AscCommon.jCa:h.Document.xj.CS;this.ma.pa(np.kLb,\n'
    'function(){h.Sec("compatibilityMode","http://schemas.microsoft.com/office/word",Ea.toString())});'
    'this.ma.pa(np.kLb,function(){h.Sec("overrideTableStyleFontSizeAndJustification","http://schemas.microsoft.com/office/word","1")});'
    'this.ma.pa(np.kLb,function(){h.Sec("enableOpenTypeFeatures","http://schemas.microsoft.com/office/word","1")});'
    'this.ma.pa(np.kLb,function(){h.Sec("doNotFlipMirrorIndents","http://schemas.microsoft.com/office/word","1")});'
)
READER = "function zH(b,e,x){this.Document=b;this.Pc=e;this.stream=x;"
SETTING = 'Ia=this.wa.Va(Ea,function($a,Na){return Pa.irf($a,Na,Sa)});"compatibilityMode"===Sa.name'
REPLACEMENTS = (
    # The native plain-text property is loaded but omitted when saving an SDT.
    ('function(){Na.$Nf(Sa.em)}));var Va=$a.Cma();',
     'function(){Na.$Nf(Sa.em)}));if(Da===Ma&&Sa.Text)Ma=PF.OGg;var Va=$a.Cma();'),
    # The header/footer parity flag is private in this pinned SDK.
    ('xf.prototype.ERc=function(b)', 'xf.prototype.docsysEvenAndOddHeaders=function(){return !!Ep};xf.prototype.ERc=function(b)'),
    # Replaying paragraph replacement during undo runs without a document outline view.
    ('Wc.prototype.dL=function(){this.Ia&&(this.Ia.$A.N8e(),this.Ia.jd.tub(wH))};',
     'Wc.prototype.dL=function(){this.Ia&&(this.Ia.$A&&this.Ia.$A.N8e(),this.Ia.jd&&this.Ia.jd.tub(wH))};'),
    # Range text must exclude generated list labels, as paragraph text does.
    ('x();var Kc=this.aj.tn(!1);nc.rp(Wb);nc.ph();return Kc};Sa.prototype.Yn=',
     'x();var Kc=this.aj.tn(!1,{Ze:false,cya:true,sGf:String.fromCharCode(9)});nc.rp(Wb);nc.ph();return Kc};Sa.prototype.Yn='),
    # Undo replaces the original fragment after decoding; its existing bookmark is not a duplicate paste.
    ('if(!b||b&&Ia&&null===Ia.FX(Ea.iG))b=new Ah',
     'if(!b||x.docsysRestoreBookmarks||b&&Ia&&null===Ia.FX(Ea.iG))b=new Ah'),
    # A style named Normal is not necessarily the document's default paragraph style.
    ('"normal"==Va&&(kb=Za);', '"normal"==Va&&1==Ma.$0a&&(kb=Za);'),
    ('null==$a.Ia&&(kb||(Ia=new Bg("Normal",null,null,Ql),Ia.qLb(),kb=Sa.ia(Ia),(cb=Na[Ia.Fa.toLowerCase().replace(/\\s/g,"")])&&Sa.Vf(cb.Ib())),$a.Ia=kb);',
     'if(null==$a.Ia){if(!kb){var name="Normal",used={};for(var id in Sa.cf)used[Sa.cf[id].Fa.toLowerCase().replace(/\\s/g,"")]=true;'
     'while(used[name.toLowerCase().replace(/\\s/g,"")])name="Default "+name;'
     'Ia=new Bg(name,null,null,Ql);Ia.qLb();Ia.docsysImplicitDefault=true;kb=Sa.ia(Ia)}$a.Ia=kb}'),
    ('null!=this.Pc.$nb&&this.Document.gg.ob.ib.qc(this.Pc.$nb);',
     'if(null!=this.Pc.$nb){this.Document.gg.ob.ib.qc(this.Pc.$nb);this.Document.gg.docsysDefaultLanguage=this.Pc.$nb.bg.La()}'),
    # SDK defaults are not an OOXML declaration: preserve language and widow control on export.
    ('ve.prototype.eef=function(){var b=new Sf;b.bq();return this.ob.Fb.tKc(b)};',
     've.prototype.eef=function(){var b=new Sf;b.bq();var result=this.ob.Fb.tKc(b);result.Br=this.ob.Fb.Br;return result};'),
    ('ve.prototype.gef=function(){var b=new Xf;b.bq();return this.ob.ib.tKc(b)};',
     've.prototype.gef=function(){var b=new Xf;b.bq();var result=this.ob.ib.tKc(b);if(this.docsysDefaultLanguage){result.bg=this.ob.ib.bg.La();for(var key in result.bg)if(this.docsysDefaultLanguage[key]===undefined&&result.bg[key]===b.bg[key])result.bg[key]=undefined}return result};'),
    # The theme effect list is read-only in this SDK; keep its complete native record.
    ('case 2:cc=xb.ld();xb.Od(cc);break;case 3:xb.Od(4);cc=xb.ld();for(Ac=0;Ac<cc;Ac++)xb.Od(1),kb.Yaa[Ac]=this.i8();',
     'case 2:var start=xb.yb-1;cc=xb.ld();xb.Od(cc);kb.docsysEffectList=Array.prototype.slice.call(xb.data,start,xb.yb);break;'
     'case 3:xb.Od(4);cc=xb.ld();for(Ac=0;Ac<cc;Ac++)xb.Od(1),kb.Yaa[Ac]=this.i8();'),
    ('Ja.Bcb(1,0,Va.ww,Ja.Wec);Ja.Bcb(3,0,Va.Yaa,Ja.ZW)};this.FTc=',
     'Ja.Bcb(1,0,Va.ww,Ja.Wec);if(Va.docsysEffectList)for(var i=0;i<Va.docsysEffectList.length;i++)Ja.Lc(Va.docsysEffectList[i]);'
     'Ja.Bcb(3,0,Va.Yaa,Ja.ZW)};this.FTc='),
    ('for(Vd=0;Vd<this.Yaa.length;++Vd)vc.Yaa[Vd]=this.Yaa[Vd].mb();return vc},Cq:',
     'for(Vd=0;Vd<this.Yaa.length;++Vd)vc.Yaa[Vd]=this.Yaa[Vd].mb();'
     'if(this.docsysEffectList)vc.docsysEffectList=this.docsysEffectList.slice();return vc},Cq:'),
    # Path gradient rectangles are skipped by the public drawing model but must survive saving.
    ('case 0:kb.AZb(xb.lb())}}xb.Qd(Gb);return kb};this.NSd=',
     'case 0:kb.AZb(xb.lb())}}while(xb.yb<Gb){var start=xb.yb,type=xb.lb();xb.Qg();'
     'if(type===0)kb.docsysFillToRect=Array.prototype.slice.call(xb.data,start,xb.yb)}xb.Qd(Gb);return kb};this.NSd='),
    ('Ja.XN(0,Va.path.path),Ja.Lc(Pa),Ja.xe());Ja.xe();break;case $a.iP:',
     'Ja.XN(0,Va.path.path),Ja.Lc(Pa),Va.path.docsysFillToRect&&Va.path.docsysFillToRect.forEach(function(value){Ja.Lc(value)}),Ja.xe());Ja.xe();break;case $a.iP:'),
    ('var vc=new Ce;vc.path=this.path;return vc},compare:',
     'var vc=new Ce;vc.path=this.path;if(this.docsysFillToRect)vc.docsysFillToRect=this.docsysFillToRect.slice();return vc},compare:'),
    ('!1===Va.Djb&&Ja.B8(1,!1);Ja.Lc(Pa);Ja.le(0);',
     'null!=Va.Djb&&Ja.B8(1,Va.Djb);Ja.Lc(Pa);Ja.le(0);'),
    # Theme script-font entries are authored data, not a disposable font cache.
    ('case 3:var cc=xb.ld();xb.Od(cc);break;default:xb.Qg()}xb.Qd(Gb)};this.gbb=',
     'case 3:var cc=xb.yb+xb.ld()+4;kb.docsysScriptFonts=[];var count=xb.ld();'
     'for(var i=0;i<count;i++){xb.Od(1);var end=xb.yb+xb.ld()+4,font={script:"",typeface:""};'
     'xb.Od(1);for(;;){var type=xb.lb();if(type===Va)break;'
     'if(type===0)font.script=xb.lc();else if(type===1)font.typeface=xb.lc()}'
     'xb.Qd(end);kb.docsysScriptFonts.push(font)}xb.Qd(cc);break;default:xb.Qg()}xb.Qd(Gb)};this.gbb='),
    ('Ja.rm(2,{Fa:Va.h1,Na:-1},Ja.Ccb)};this.nLf=',
     'Ja.rm(2,{Fa:Va.h1,Na:-1},Ja.Ccb);if(Va.docsysScriptFonts){'
     'Ja.le(3);Ja.bo(Va.docsysScriptFonts.length);for(var i=0;i<Va.docsysScriptFonts.length;i++){'
     'Ja.le(0);Ja.Lc(Ia);Ja.Ds(0,Va.docsysScriptFonts[i].script);'
     'Ja.Ds(1,Va.docsysScriptFonts[i].typeface);Ja.Lc(Pa);Ja.xe()}Ja.xe()}};this.nLf='),
    ('vc.sG.ogd(this.sG.h1);return vc},Qh:',
     'vc.sG.ogd(this.sG.h1);if(this.mJ.docsysScriptFonts)vc.mJ.docsysScriptFonts=JSON.parse(JSON.stringify(this.mJ.docsysScriptFonts));'
     'if(this.sG.docsysScriptFonts)vc.sG.docsysScriptFonts=JSON.parse(JSON.stringify(this.sG.docsysScriptFonts));return vc},Qh:'),
    # Imported documents keep their entries, including an empty list. Fresh
    # documents have no marker and retain the pinned SDK defaults.
    (WRITER, 'this.rKf=function(){var h=this;'
     'if(h.Document.xj.docsysCompatSettings!==undefined){'
     'h.Document.xj.docsysCompatSettings.forEach(function(setting){'
     'h.ma.pa(np.kLb,function(){h.Sec(setting.name,setting.url,setting.value)})});'
     '}else{var ' + WRITER.split("var h=this,", 1)[1] + '}'),
    (READER, READER + 'this.Document.xj.docsysCompatSettings=[];'),
    (SETTING, SETTING.replace(';"compatibilityMode"',
                             ';this.Document.xj.docsysCompatSettings.push(Sa);"compatibilityMode"')),
)


def patched_word_sdk(content):
    original = content
    if all(content.count(after.encode()) == 1 for _, after in REPLACEMENTS):
        for before, after in reversed(REPLACEMENTS):
            original = original.replace(after.encode(), before.encode())
    if hashlib.sha256(original).hexdigest() != BASE_SHA256:
        raise ValueError("Word SDK does not match the pinned 7.0.1 build 37 artifact")
    for before, after in REPLACEMENTS:
        if original.count(before.encode()) != 1:
            raise ValueError("Word SDK compatibility patch anchor mismatch")
        original = original.replace(before.encode(), after.encode())
    if hashlib.sha256(original).hexdigest() != PATCHED_SHA256:
        raise ValueError("Patched Word SDK digest mismatch")
    return original


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sdk", type=Path, help="Deployment copy of sdkjs/word/sdk-all.js")
    args = parser.parse_args()
    args.sdk.write_bytes(patched_word_sdk(args.sdk.read_bytes()))
    print("Word compatibility settings patch: " + hashlib.sha256(args.sdk.read_bytes()).hexdigest())
