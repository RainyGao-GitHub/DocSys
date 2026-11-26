#!/usr/bin/env python3
"""Build the coediting service, run-property and presentation fidelity overlays.

The rest of the conversion engine remains a pinned binary dependency. This does
not build the full Office source tree or install anything into a running app.
"""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[2]
BASE_SHA256 = "23dd35923d8a4ef822bf225f694247688be9194387a08511595e8517fe64303f"
PRESENTATION_SDK_SHA256 = "281fbd6e5b3a2a449b8b2a307a622321901a60bd95e9ff71ee6b6fb0333d9df0"
PATCHED_PRESENTATION_SDK_SHA256 = "4b9dabc68b59510435389b9150c31fc003272e420c30308bd89e514c018e662e"


def patched_presentation_sdk(content):
    digest = hashlib.sha256(content).hexdigest()
    if digest == PATCHED_PRESENTATION_SDK_SHA256:
        return content
    if digest != PRESENTATION_SDK_SHA256:
        raise ValueError("Presentation SDK must match the pinned 7.0.1 build 37 artifact")
    patches = [
        # East Asian simplified Chinese numbering must not use the decimal fallback.
        ('case bt:break;default:Fa+=""+y+"."}this.sBb=Fa;',
         'case 17:Fa=AscCommon.cab(y,Asc.tf.ZKb).split(String.fromCharCode(9675)).join(String.fromCharCode(38646))+".";break;case 18:Fa=AscCommon.cab(y,Asc.tf.ZKb).split(String.fromCharCode(9675)).join(String.fromCharCode(38646));break;'
         'case bt:break;default:Fa+=""+y+"."}this.sBb=Fa;'),
        # Effective font resolution must not mutate the direct properties merged by reference.
        ("Re.prototype.LV=function(c){this.Nb&&c&&(",
         "Re.prototype.LV=function(c){if(this.Nb)this.Nb=this.Nb.La();"
         "if(this.hf)this.hf={Fa:this.hf.Fa,Na:this.hf.Na};this.Nb&&c&&("),
        # Truncation loses one EMU on every save of a table row after float conversion.
        ("36E3*(qb.fa.od.qa+Sc+Mb+Yc/2+Id/2)>>0",
         "Math.round(36E3*(qb.fa.od.qa+Sc+Mb+Yc/2+Id/2))"),
        # Preserve native table grid and line widths exactly in EMUs.
        ("36E3*Mb[ub]>>0", "Math.round(36E3*Mb[ub])"),
        ("if(ub||Mb)Ya.le(0),Ya.Lc(Ka),Mb&&Ya.Tk(3,36E3*qb.Db>>0),Ya.Lc(Ua),Ya.xk(0,qb.hb,Ya.ZW),Ya.xe()",
         "if(ub||Mb)Ya.le(0),Ya.Lc(Ka),Mb&&Ya.Tk(3,Math.round(36E3*qb.Db)),Ya.Lc(Ua),"
         "Ya.xk(0,qb.hb,Ya.ZW),qb.tc&&qb.tc!==7&&Ya.xk(1,qb.tc-1,Ya.bMf),Ya.xe()"),
        ("gc.hb=Ad.vb;gc.Db=null==Ad.w?12700:Ad.w>>0;", "gc.hb=Ad.vb;gc.tc=null==Ad.ZJ?0:Ad.ZJ+1;gc.Db=null==Ad.w?12700:Ad.w>>0;"),
        ("gc.vb&&(wc.hb=gc.vb);wc.Db=null==gc.w?",
         "gc.vb&&(wc.hb=gc.vb);wc.tc=null==gc.ZJ?0:gc.ZJ+1;wc.Db=null==gc.w?"),
        # The split command can split a merge at existing grid lines instead of equal slices.
        ("ug.prototype.UR=function(c,f,y){", "ug.prototype.UR=function(c,f,y,splitOnGrid){"),
        ("Ya=ob/c;var nb=", "Ya=splitOnGrid?Math.min.apply(null,this.Us.slice(Ua,Ua+ab)):ob/c;var nb="),
        ("Bb=0;f=hb+Ya;for(Ka=Ua;Ka<Ua+ab;Ka++)", "Bb=0;f=hb+Ya;if(!splitOnGrid)for(Ka=Ua;Ka<Ua+ab;Ka++)"),
        ("Ka.KZa(r.La()),Bb=1;Bb<c;Bb++)hb=f.B7(ab.Kb+Bb,f,null,!1),hb.yra(Ka.fa),hb.zQc(qb[Bb]),hb.KZa(r.La()),hb.mLb(Ka)",
         "Ka.KZa(splitOnGrid?new Eh(zi,this.Us[Ka.Ra.Xi(Ka.Na).Kh]):r.La()),Bb=1;Bb<c;Bb++)hb=f.B7(ab.Kb+Bb,f,null,!1),hb.yra(Ka.fa),hb.zQc(qb[Bb]),hb.KZa(splitOnGrid?new Eh(zi,this.Us[Ka.Ra.Xi(Ka.Na).Kh+Bb]):r.La()),hb.mLb(Ka)"),
        # Presentation merges keep every slide-table row, even if it only contains continuations.
        ("for(Fa=f.length-1;0<=Fa;Fa--)this.ama(f[Fa])}};ug.prototype.ama=",
         "if(c||!this.xa||this.xa.Yb()!==AscDFH.By)for(Fa=f.length-1;0<=Fa;Fa--)this.ama(f[Fa])}};ug.prototype.ama="),
        # Shape clipboard geometry also uses millimeters; truncation drifts on restore.
        ("this.aX=function(qb,ub,Mb){null!=ub&&this.ur(qb,ub*Mb>>0)};",
         "this.aX=function(qb,ub,Mb){null!=ub&&this.ur(qb,Mb===36000?Math.round(ub*Mb):ub*Mb>>0)};"),
        # Keep the DrawingML underline code through native history and the slide binary.
        ("case 18:gc.Di=12!=wc.lb()", "case 18:Ad=wc.lb();gc.Di=Ad===12?false:Ad===13?true:Ad"),
        ("Ya.XN(18,!0===qb.Di?13:12)", "Ya.XN(18,qb.Di===true?13:qb.Di===false?12:qb.Di)"),
        ("c.jb(this.Di),y|=4", "c.ra(typeof this.Di==='number'?this.Di+2:Number(this.Di)),y|=4"),
        ("f&4&&(this.Di=c.gb())", "f&4&&(this.Di=c.lb(),this.Di=this.Di<2?!!this.Di:this.Di-2)"),
        # Draw both underline strokes for the native double-underline code.
        ("!0===Sc.Di&&hb.ia(Ka,Ka,f,f+Ia,gc,wc.r,wc.rb,wc.b,Da,Sc)",
         "Sc.Di!==false&&Sc.Di!=null&&(hb.ia(Ka,Ka,f,f+Ia,gc,wc.r,wc.rb,wc.b,Da,Sc),"
         "Sc.Di===4&&hb.ia(Ka+2*gc,Ka+2*gc,f,f+Ia,gc,wc.r,wc.rb,wc.b,Da,Sc))", 3),
        ("Ya.Tk(5,36E3*Mb.Qe)", "Ya.Tk(5,Math.round(36E3*Mb.Qe))"),
        ("1E5*Mb.wc>>0", "Math.round(1E5*Mb.wc)"),
        ("Mb.wc/.00352777778>>0", "Math.round(Mb.wc/.00352777778)"),
        ("Mb.Ng/.00352777778>>0", "Math.round(Mb.Ng/.00352777778)"),
        ("Mb.Bj/.00352777778>>0", "Math.round(Mb.Bj/.00352777778)"),
        ("7200*qb.dc/25.4>>0", "Math.round(7200*qb.dc/25.4)"),
        ("AscCommon.GB==qb.ti&&Ya.ur(2,3E4)", "AscCommon.GB==qb.ti?Ya.ur(2,3E4):AscCommon.pJ===qb.ti&&Ya.ur(2,0)"),
        ("0<Ad&&(gc.ti=AscCommon.GB);break;case 3:wc.lc()",
         "gc.ti=0<Ad?AscCommon.GB:AscCommon.pJ;break;case 3:wc.lc()"),
        ("this.Sm=hb;if(hb=this.parent)", "this.Sm=hb;this.Tb.tjb=!0;if(hb=this.parent)"),
        # Notes may contain ordinary text boxes instead of a body placeholder.
        ("b[x].Ry&&!b[x].Ry.Qnh()&&gc.push(b[x].Ry)",
         "b[x].Ry&&gc.push(b[x].Ry)"),
        # The reader already stores percentage spacing in Z4/b5.
        ("Ya.ur(1,Sc),Ya.Lc(Ua),Ya.xe());Mb.Bj",
         "Ya.ur(null!=Mb.Z4?0:1,null!=Mb.Z4?Mb.Z4:Sc),Ya.Lc(Ua),Ya.xe());Mb.Bj"),
        ("Ya.ur(1,Sc),Ya.Lc(Ua),Ya.xe())}Mb=qb.uhc",
         "Ya.ur(null!=Mb.b5?0:1,null!=Mb.b5?Mb.b5:Sc),Ya.Lc(Ua),Ya.xe())}Mb=qb.uhc"),
        # Keep script fonts on the current font collection, including copies.
        ("case 3:var Ad=wc.ld();wc.Od(Ad);break;default:wc.Qg()}wc.Qd(gd)};this.gbb=",
         'case 3:var Ad=wc.yb+wc.ld()+4;gc.docsysScriptFonts=[];var b=wc.ld();'
         'for(var e=0;e<b;++e){wc.Od(1);var x=wc.yb+wc.ld()+4,h={script:"",typeface:""};'
         'wc.Od(1);for(;;){var Ea=wc.lb();if(Ea==qb)break;'
         '0==Ea?h.script=wc.lc():1==Ea&&(h.typeface=wc.lc())}'
         'wc.Qd(x);gc.docsysScriptFonts.push(h)}wc.Qd(Ad);break;'
         'default:wc.Qg()}wc.Qd(gd)};this.gbb='),
        ("Ya.rm(2,{Fa:qb.h1,Na:-1},Ya.Ccb)};this.nLf=",
         "Ya.rm(2,{Fa:qb.h1,Na:-1},Ya.Ccb);if(qb.docsysScriptFonts){"
         "Ya.le(3);Ya.bo(qb.docsysScriptFonts.length);"
         "for(var ub=0;ub<qb.docsysScriptFonts.length;++ub){Ya.le(0);Ya.Lc(Ka);"
         "Ya.Ds(0,qb.docsysScriptFonts[ub].script);"
         "Ya.Ds(1,qb.docsysScriptFonts[ub].typeface);Ya.Lc(Ua);Ya.xe()}Ya.xe()}};this.nLf="),
        ("Jc.sG.ogd(this.sG.h1);return Jc},Qh:",
         "Jc.sG.ogd(this.sG.h1);"
         "if(this.mJ.docsysScriptFonts)Jc.mJ.docsysScriptFonts=JSON.parse(JSON.stringify(this.mJ.docsysScriptFonts));"
         "if(this.sG.docsysScriptFonts)Jc.sG.docsysScriptFonts=JSON.parse(JSON.stringify(this.sG.docsysScriptFonts));"
         "return Jc},Qh:"),
        # Kerning is discarded by the released reader and writer.
        ("case 8:wc.Od(4);break;case 9:wc.Od(1);break;case 10:Ad=wc.lc()",
         "case 8:gc.docsysKern=wc.cb();break;case 9:wc.Od(1);break;case 10:Ad=wc.lc()"),
        ("Ya.gj(7,qb.Fe);var Mb=null;",
         "Ya.gj(7,qb.Fe);Ya.Tk(8,qb.docsysKern);var Mb=null;"),
        ("Re.prototype.ee=function(c,f){this.gd=",
         "Re.prototype.ee=function(c,f){this.docsysKern=qh(f,c.docsysKern);this.gd="),
        ("Re.prototype.La=function(c,f){var y=new Re;",
         "Re.prototype.La=function(c,f){var y=new Re;y.docsysKern=this.docsysKern;"),
        ("Re.prototype.qc=function(c){Da!=c.gd",
         "Re.prototype.qc=function(c){Da!=c.docsysKern&&(this.docsysKern=c.docsysKern);Da!=c.gd"),
        ("case 2:gd.Od(1);break;case 3:gd.Od(1);break;case 4:gd.Od(1);break;case 5:wc.Zb.Qe",
         "case 2:wc.docsysEastAsiaBreak=gd.gb();break;case 3:gd.Od(1);break;"
         "case 4:wc.docsysHangingPunct=gd.gb();break;case 5:wc.Zb.Qe"),
        ("case 6:gd.Od(1);break;case 7:wc.nc=gd.cb()",
         "case 6:wc.docsysLatinBreak=gd.gb();break;case 7:wc.nc=gd.cb()"),
        ("case 10:gd.Od(1)}}for(var e=new AscFormat.Wwa",
         "case 10:wc.docsysRtl=gd.gb()}}for(var e=new AscFormat.Wwa"),
        ("Ya.Tk(7,qb.$X);Ya.Lc(Ua);if(f!==ub",
         "Ya.Tk(7,qb.$X);if(ub){Ya.gj(2,ub.docsysEastAsiaBreak);Ya.gj(4,ub.docsysHangingPunct);"
         "Ya.gj(6,ub.docsysLatinBreak);Ya.gj(10,ub.docsysRtl)}Ya.Lc(Ua);if(f!==ub"),
        ("sh.prototype.La=function(c,f){var y=new sh;",
         "sh.prototype.La=function(c,f){var y=new sh;"
         "y.docsysEastAsiaBreak=this.docsysEastAsiaBreak;y.docsysHangingPunct=this.docsysHangingPunct;"
         "y.docsysLatinBreak=this.docsysLatinBreak;y.docsysRtl=this.docsysRtl;"),
        ("sh.prototype.ee=function(c){this.qr=",
         "sh.prototype.ee=function(c){this.docsysEastAsiaBreak=c.docsysEastAsiaBreak;"
         "this.docsysHangingPunct=c.docsysHangingPunct;this.docsysLatinBreak=c.docsysLatinBreak;"
         "this.docsysRtl=c.docsysRtl;this.qr="),
        ("sh.prototype.qc=function(c){Da!=c.qr",
         "sh.prototype.qc=function(c){"
         "if(Da!=c.docsysEastAsiaBreak)this.docsysEastAsiaBreak=c.docsysEastAsiaBreak;"
         "if(Da!=c.docsysHangingPunct)this.docsysHangingPunct=c.docsysHangingPunct;"
         "if(Da!=c.docsysLatinBreak)this.docsysLatinBreak=c.docsysLatinBreak;"
         "if(Da!=c.docsysRtl)this.docsysRtl=c.docsysRtl;Da!=c.qr"),
        ("var gc=this.stream,wc=gc.yb+gc.ld()+4,gd=" + '"";for(gc.Od(1);;){var Ad=gc.lb();if(Ad==qb)break;switch(Ad){case 0:gc.lc();break;case 1:gc.lc();break;case 2:gc.lc();break;case 3:gd=',
         'var gc=this.stream,wc=gc.yb+gc.ld()+4,gd="";this.docsysReadFont={};'
         'for(gc.Od(1);;){var Ad=gc.lb();if(Ad==qb)break;switch(Ad){'
         'case 0:this.docsysReadFont.charset=gc.lc();break;'
         'case 1:this.docsysReadFont.panose=gc.lc();break;'
         'case 2:this.docsysReadFont.pitchFamily=gc.lc();break;case 3:gd='),
        ("gc.uZb(this.gbb());break;case 1:gc.xgd(this.gbb());break;case 2:gc.ogd(this.gbb());break;",
         "gc.uZb(this.gbb());gc.docsysLatinFont=this.docsysReadFont;break;"
         "case 1:gc.xgd(this.gbb());gc.docsysEaFont=this.docsysReadFont;break;"
         "case 2:gc.ogd(this.gbb());gc.docsysCsFont=this.docsysReadFont;break;"),
        ("Ya.rm(0,{Fa:qb.cI,Na:-1},Ya.Ccb);Ya.rm(1,{Fa:qb.lX,Na:-1},Ya.Ccb);Ya.rm(2,{Fa:qb.h1,Na:-1},Ya.Ccb);",
         "Ya.rm(0,{Fa:qb.cI,Na:-1,docsysFont:qb.docsysLatinFont},Ya.Ccb);"
         "Ya.rm(1,{Fa:qb.lX,Na:-1,docsysFont:qb.docsysEaFont},Ya.Ccb);"
         "Ya.rm(2,{Fa:qb.h1,Na:-1,docsysFont:qb.docsysCsFont},Ya.Ccb);"),
        ("this.Ccb=function(qb){Ya.Lc(Ka);",
         "this.Ccb=function(qb){Ya.Lc(Ka);if(qb&&qb.docsysFont){"
         "Ya.Cf(0,qb.docsysFont.charset);Ya.Cf(1,qb.docsysFont.panose);Ya.Cf(2,qb.docsysFont.pitchFamily)}"),
        # DrawingML run font record 6 is the symbol slot. Keep it separate from
        # the layout fonts: it must survive copying and history, but not affect fallback.
        ("case 5:gc.Nb.Og={Fa:this.gbb(),Na:-1};break;case 6:wc.Qg();break;",
         "case 5:gc.Nb.Og={Fa:this.gbb(),Na:-1};break;"
         "case 6:var symbol=this.gbb(),meta=this.docsysReadFont;"
         "gc.docsysSymbolFont=JSON.stringify([symbol,meta.charset,meta.panose,meta.pitchFamily]);break;"),
        ("Ya.xk(5,qb.Nb.Og,Ya.Ccb));null!=ub",
         "Ya.xk(5,qb.Nb.Og,Ya.Ccb));if(qb.docsysSymbolFont){var symbol=JSON.parse(qb.docsysSymbolFont);"
         "Ya.xk(6,{Fa:symbol[0],docsysFont:{charset:symbol[1],panose:symbol[2],pitchFamily:symbol[3]}},Ya.Ccb)}null!=ub"),
        ("Re.prototype.La=function(c,f){var y=new Re;y.docsysKern=this.docsysKern;",
         "Re.prototype.La=function(c,f){var y=new Re;y.docsysKern=this.docsysKern;y.docsysSymbolFont=this.docsysSymbolFont;"),
        ("Re.prototype.ee=function(c,f){this.docsysKern=qh(f,c.docsysKern);",
         "Re.prototype.ee=function(c,f){this.docsysSymbolFont=c.docsysSymbolFont;this.docsysKern=qh(f,c.docsysKern);"),
        ("Re.prototype.qc=function(c){Da!=c.docsysKern",
         "Re.prototype.qc=function(c){Da!=c.docsysSymbolFont&&(this.docsysSymbolFont=c.docsysSymbolFont);Da!=c.docsysKern"),
        ("Re.prototype.su=function(c){return!c||this.gd",
         "Re.prototype.su=function(c){return!c||this.docsysSymbolFont!==c.docsysSymbolFont||this.gd"),
        ("Re.prototype.Ih=function(c){Da!==this.gd",
         "Re.prototype.Ih=function(c){this.docsysSymbolFont!==c.docsysSymbolFont&&(this.docsysSymbolFont=Da);Da!==this.gd"),
        ("Re.prototype.Xj=function(){return Da!==this.gd",
         "Re.prototype.Xj=function(){return Da!==this.docsysSymbolFont||Da!==this.gd"),
        # Bit 31 is unused in this pinned 32-bit run-property presence mask.
        ("Da!=this.Pn&&(this.Pn.yc(c),y|=1073741824);var r=c.ua;",
         "Da!=this.Pn&&(this.Pn.yc(c),y|=1073741824);"
         "Da!=this.docsysSymbolFont&&(c.Vb(this.docsysSymbolFont),y|=2147483648);var r=c.ua;"),
        ("f&1073741824&&(this.Pn=new AscFormat.ux,this.Pn.xc(c))};Re.prototype.Exa=",
         "f&1073741824&&(this.Pn=new AscFormat.ux,this.Pn.xc(c));"
         "this.docsysSymbolFont=f&2147483648?c.lc():Da};Re.prototype.Exa="),
        ("e.zn.type==AscFormat.sha?e.zn.RM=this.gbb():gd.Qg()",
         "e.zn.type==AscFormat.sha?(e.zn.RM=this.gbb(),e.zn.docsysFont=this.docsysReadFont):gd.Qg()"),
        ("Ya.xk(AscFormat.sha,{Fa:Mb.zn.RM,Na:-1},Ya.Ccb)",
         "Ya.xk(AscFormat.sha,{Fa:Mb.zn.RM,Na:-1,docsysFont:Mb.zn.docsysFont},Ya.Ccb)"),
        ("Jc.type=this.type;Jc.RM=this.RM;return Jc",
         "Jc.type=this.type;Jc.RM=this.RM;Jc.docsysFont=this.docsysFont;return Jc"),
        ("this.type=Jc.type,this.RM=Jc.RM)",
         "this.type=Jc.type,this.RM=Jc.RM,this.docsysFont=Jc.docsysFont)"),
        ("Jc.mJ.uZb(this.mJ.cI);",
         "Jc.mJ.docsysLatinFont=this.mJ.docsysLatinFont;Jc.mJ.docsysEaFont=this.mJ.docsysEaFont;"
         "Jc.mJ.docsysCsFont=this.mJ.docsysCsFont;Jc.sG.docsysLatinFont=this.sG.docsysLatinFont;"
         "Jc.sG.docsysEaFont=this.sG.docsysEaFont;Jc.sG.docsysCsFont=this.sG.docsysCsFont;Jc.mJ.uZb(this.mJ.cI);"),
        # The coediting codec must retain the untouched font declarations.
        ("this.mJ.yc(Jc);this.sG.yc(Jc)},xc:function(Jc){this.mJ.xc(Jc);this.sG.xc(Jc)}",
         "this.mJ.yc(Jc);this.sG.yc(Jc);Jc.Vb(this.name);"
         "[this.mJ,this.sG].forEach(function(slot){Jc.Vb(JSON.stringify([slot.docsysLatinFont,slot.docsysEaFont,slot.docsysCsFont,slot.docsysScriptFonts]))})},"
         "xc:function(Jc){this.mJ.xc(Jc);this.sG.xc(Jc);this.name=Jc.lc();"
         "[this.mJ,this.sG].forEach(function(slot){var m=JSON.parse(Jc.lc());"
         "slot.docsysLatinFont=m[0];slot.docsysEaFont=m[1];slot.docsysCsFont=m[2];slot.docsysScriptFonts=m[3]})}"),
        ("var Jc=new n;Jc.mJ.docsysLatinFont", "var Jc=new n;Jc.name=this.name;Jc.mJ.docsysLatinFont"),
        # The native theme model skips the effect record. Preserve it through save.
        ("gc.ww[b]=this.ebb();break;case 2:Ad=wc.ld();wc.Od(Ad);break;",
         "gc.ww[b]=this.ebb();break;case 2:var start=wc.yb-1;Ad=wc.ld();wc.Od(Ad);"
         "gc.docsysEffectList=Array.prototype.slice.call(wc.data,start,wc.yb);break;"),
        ("Ya.Wec);Ya.Bcb(3,0,qb.Yaa,Ya.ZW)",
         "Ya.Wec);if(qb.docsysEffectList)qb.docsysEffectList.forEach(function(value){Ya.Lc(value)});Ya.Bcb(3,0,qb.Yaa,Ya.ZW)"),
        ("case 0:gc.AZb(wc.lb())}}wc.Qd(gd);return gc};this.NSd=",
         "case 0:gc.AZb(wc.lb())}}while(wc.yb<gd){var start=wc.yb,type=wc.lb();wc.Qg();"
         "if(type===0)gc.docsysFillToRect=Array.prototype.slice.call(wc.data,start,wc.yb)}wc.Qd(gd);return gc};this.NSd="),
        ("Ya.XN(0,qb.path.path),Ya.Lc(Ua),Ya.xe())",
         "Ya.XN(0,qb.path.path),Ya.Lc(Ua),qb.path.docsysFillToRect&&qb.path.docsysFillToRect.forEach(function(value){Ya.Lc(value)}),Ya.xe())"),
        ("!1===qb.Djb&&Ya.B8(1,!1)", "null!=qb.Djb&&Ya.B8(1,qb.Djb)"),
        # The post-edit repaint loads images from FKd, including shared master objects.
        ("this.Le[f].kJ(c);return c};Zg.prototype.aDa=",
         "this.Le[f].kJ(c);this.QM.forEach(function(master){master.rg.Kc.forEach(function(shape){if(shape.kJ)shape.kJ(c)})});return c};Zg.prototype.aDa="),
        # An unspecified userDrawn attribute is false in PresentationML.
        ('this.NWa=this.Wzc=!1;this.type=null;this.E8a=!0;',
         'this.NWa=this.Wzc=!1;this.type=null;this.E8a=null;'),
        # Use the native master style record for history, including kerning and line-break rules.
        ("Jc.jb(Qc(this.eka));Qc(this.eka)&&this.eka.yc(Jc);Jc.jb(Qc(this.Nia));Qc(this.Nia)&&this.Nia.yc(Jc);"
         "Jc.jb(Qc(this.zfa));Qc(this.zfa)&&this.zfa.yc(Jc)},xc:function(Jc){Jc.gb()?(this.eka=new zb,this.eka.xc(Jc)):this.eka=null;"
         "Jc.gb()?(this.Nia=new zb,this.Nia.xc(Jc)):this.Nia=null;Jc.gb()?(this.zfa=new zb,this.zfa.xc(Jc)):this.zfa=null}",
         "var writer=new AscCommon.JDb;writer.le(0);writer.oPf(this);writer.xe();Jc.Vb(writer.pka())},"
         "xc:function(Jc){var bytes=AscCommon.EV.decode(Jc.lc()),reader=new AscCommon.E7;"
         "reader.stream=new AscCommon.RCa(bytes,bytes.length);reader.stream.lb();var styles=reader.pwf();"
         "this.eka=styles.eka;this.Nia=styles.Nia;this.zfa=styles.zfa}"),
        ("function(c,f){c.cma=f};AscDFH.Ek[AscDFH.lrg]",
         "function(c,f,remote){c.cma=f;if(remote&&!Ha.NATIVE_EDITOR_ENJINE)c.hj.Le.forEach(function(slide){if(slide.Rs.ns===c)slide.dSe()})};AscDFH.Ek[AscDFH.lrg]"),
        ("function(Jc,ue){Jc.eg.bn=ue};Fc[AscDFH.wpc]",
         "function(Jc,ue,remote){Jc.eg.bn=ue;if(remote&&!c.NATIVE_EDITOR_ENJINE&&c.editor)c.editor.Ea.Ua.Le.forEach(function(slide){if(slide.Rs.ns.gq===Jc)slide.dSe()})};Fc[AscDFH.wpc]"),

        # The converter may import empty timing containers. Do not persist them on slides.
        ("this.xk(3,qb.timing,function(){qb.timing.bvc(ub)});this.o_a(4,qb.G6a)",
         "if(qb.timing&&(qb.timing.cqb&&qb.timing.cqb.list.length||qb.timing.H8d&&qb.timing.H8d.list.length))"
         "this.xk(3,qb.timing,function(){qb.timing.bvc(ub)});this.o_a(4,qb.G6a)"),
        # Slide timing nodes have IDs but the released collaboration reader cannot reconstruct them.
        # Carry the native presentation binary timing record in the existing history item.
        ("AscDFH.Ca[AscDFH.zrg]=AscDFH.zd;",
         "AscDFH.Ca[AscDFH.zrg]=AscDFH.wz;"
         "function TimingHistory(timing){this.timing=timing}"
         "TimingHistory.prototype.encode=function(){var writer=new AscCommon.JDb;"
         "writer.le(0);this.timing.bvc(writer);writer.xe();return writer.pka()};"
         "TimingHistory.prototype.yc=function(out){out.Vb(this.encode())};"
         "TimingHistory.prototype.xc=function(input){this.binary=input.lc()};"
         "TimingHistory.prototype.read=function(slide){if(this.timing)return this.timing;"
         "var bytes=AscCommon.EV.decode(this.binary),reader=new AscCommon.E7;"
         "reader.stream=new AscCommon.RCa(bytes,bytes.length);reader.stream.lb();"
         "function add(shape){reader.Drc[shape.ywd()]=shape;(shape.Kc||[]).forEach(add)}"
         "slide.rg.Kc.forEach(add);var timing=new AscFormat.aBc;timing.k4(reader);reader.vTa();return timing};"
         "AscDFH.ZO[AscDFH.zrg]=TimingHistory;"
         "AscFormat.docsysTimingHistory=TimingHistory;"),
        ("AscDFH.Ek[AscDFH.zrg]=function(c,f){c.timing=f}",
         "AscDFH.Ek[AscDFH.zrg]=function(c,f){c.timing=f?f.read(c):null}"),
        ("new AscDFH.zd(this,AscDFH.zrg,this.timing,c)",
         "new AscDFH.wz(this,AscDFH.zrg,this.timing&&new TimingHistory(this.timing),c&&new TimingHistory(c))"),
        # The Java converter already imports and exports presentation record 7 (SectionLst).
        # Its PPTX writer emits slide IDs as 256 + slide index. Keep live membership by slide ID.
        ("this.Le=[];this.QM=[]",
         "this.Le=[];this.docsysSections=[];this.QM=[]"),
        ("case 10:wc.utb(Ad.G6a);",
         "case 7:var sections=Ad.docsysSections;gc.Od(9);var count=gc.ld();"
         "for(var i=0;i<count;i++){gc.Od(6);var section={id:'',name:'',slides:[]};"
         "for(var key;(key=gc.lb())!==qb;){if(key===0)section.id=gc.lc();if(key===1)section.name=gc.lc()}"
         "gc.Od(5);var size=gc.ld();for(var j=0;j<size;j++){gc.Od(1);var end=gc.yb+gc.ld()+4;gc.Od(1);"
         "for(var key;(key=gc.lb())!==qb;){if(key===0)section.slides.push(Number(gc.lc())-256);if(key===1)gc.lc()}"
         "gc.Qd(end)}sections.push(section)}break;case 10:wc.utb(Ad.G6a);"),
        ("this.hj.Aod(gd,this.kcc(gd));this.Ec&&(this.Ec.chc=b)",
         "this.hj.Aod(gd,this.kcc(gd));var presentation=this.hj;presentation.docsysSections.forEach(function(section){"
         "section.slides=section.slides.map(function(index){return presentation.Le[index]&&presentation.Le[index].Ya}).filter(Boolean)});"
         "this.Ec&&(this.Ec.chc=b)"),
        ("qb.Ec.aga&&(this.le(8)",
         "if(qb.docsysSections.length){this.le(7);this.le(0);this.bo(qb.docsysSections.length);"
         "qb.docsysSections.forEach(function(section){Ya.le(0);Ya.Lc(Ka);Ya.Ds(0,section.id);Ya.Ds(1,section.name);Ya.Lc(Ua);"
         "var assigned=section.slides,pages=qb.Le.map(function(slide,index){return assigned.indexOf(slide.Ya)!==-1?256+index:null}).filter(Boolean);"
         "Ya.le(0);Ya.bo(pages.length);pages.forEach(function(id){Ya.le(0);Ya.Lc(Ka);Ya.Ds(0,String(id));Ya.Lc(Ua);Ya.xe()});"
         "Ya.xe();Ya.xe()});this.xe();this.xe()}qb.Ec.aga&&(this.le(8)"),
        ("Zg.prototype.Rsh=function",
         "AscDFH.docsysSections=AscDFH.Gqg+150;AscDFH.Ca[AscDFH.docsysSections]=AscDFH.lu;"
         "AscDFH.Ek[AscDFH.docsysSections]=function(doc,json){doc.docsysSections=JSON.parse(json)};"
         "Zg.prototype.docsysSetSections=function(sections){"
         "Ff.ia(new AscDFH.lu(this,AscDFH.docsysSections,JSON.stringify(this.docsysSections),JSON.stringify(sections)));"
         "this.docsysSections=sections};Zg.prototype.Rsh=function"),
    ]
    for before, after, *count in patches:
        before, after = before.encode(), after.encode()
        if content.count(before) != (count[0] if count else 1):
            raise ValueError("Presentation SDK unexpected patch anchor count: " + before.decode())
        content = content.replace(before, after)
    if hashlib.sha256(content).hexdigest() != PATCHED_PRESENTATION_SDK_SHA256:
        raise ValueError("Patched presentation SDK digest mismatch")
    return content


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--websocket-source", type=Path, required=True)
    parser.add_argument("--office-source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--base-engine", type=Path, default=ROOT / "WebRoot/WEB-INF/lib/mxsdoc.jar",
                        help="Pinned release jar, separate from an already installed source-built overlay")
    parser.add_argument("--presentation-sdk", type=Path,
                        default=ROOT / "WebRoot/web/static/office-editor/sdkjs/slide/sdk-all.js",
                        help="Pinned unmodified slide SDK; a patched copy is written to the output only")
    args = parser.parse_args()
    source = args.websocket_source.resolve()
    office = args.office_source.resolve()
    engine_sources = [office / "OOXML/BinDocxRW/Binary_rPrReader.java",
                      office / "OOXML/BinDocxRW/Binary_rPrWriter.java",
                      office / "OOXML/PPTX/Logic/FontCollection.java",
                      office / "OOXML/PPTX/Logic/TextFont.java"]
    output = args.output.resolve()
    if not (source / "OfficeBase.java").is_file():
        raise ValueError("Expected the RainyGao/websocket source root")
    if not all(p.is_file() for p in engine_sources):
        raise ValueError("Expected the RainyGao/DocSys-Office source root")
    if output.exists() and list(output.iterdir()):
        raise ValueError("Output must be empty; old classes must not enter a clean build")
    base = args.base_engine.resolve()
    if hashlib.sha256(base.read_bytes()).hexdigest() != BASE_SHA256:
        raise ValueError("Released engine hash changed; review the symbol mapping before building")
    presentation_sdk = patched_presentation_sdk(args.presentation_sdk.read_bytes())
    output.mkdir(parents=True, exist_ok=True)
    java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
    tomcat = Path.home() / ".local/share/docsys-dev/apache-tomcat-9.0.123"
    libraries = sorted((ROOT / "WebRoot/WEB-INF/lib").glob("*.jar"))
    dependencies = [tomcat / "lib/servlet-api.jar", *[p for p in libraries if p.name != "mxsdoc.jar"]]
    for folder in ["tools", "bootstrap", "engine-classes", "service-classes", "classes",
                   "test-classes", "empty-sourcepath", "engine-sources"]:
        (output / folder).mkdir()
    # Adapt the two font sources to the pinned dependency names. Other engine
    # classes keep their existing binary signatures; no stubs or engine rewrite.
    staged_fonts = []
    for font in engine_sources[2:]:
        font_source = font.read_text()
        for before, after in [
            ("com.DocSystem.websocket.office.xml.XmlUtils.CXmlNode", "com.DocSystem.websocket.office.t.a.e"),
            ("com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader", "com.DocSystem.websocket.office.t.a.c"),
            ("com.DocSystem.websocket.office.xml.XmlUtils.XmlUtilsStatic", "com.DocSystem.websocket.office.t.a.j"),
            ("com.DocSystem.websocket.office.common.BaseDefinition.NSBinPptxRWBase",
             "com.DocSystem.websocket.office.common.BaseDefinition.h"),
            ("CXmlNode", "e"), ("CXmlLiteReader", "c"), ("XmlUtilsStatic", "j"),
            ("NSBinPptxRWBase", "h"), ("node.GetName()", "node.e()"),
            ("oNode.GetName()", "oNode.e()"), (".GetNodes(", ".b("),
            (".GetAttributeIfExist(", ".j("), (".GetAttribute(", ".h(")]:
            font_source = font_source.replace(before, after)
        staged = output / "engine-sources" / font.name
        staged.write_text(font_source)
        staged_fonts.append(staged)
    sdk_target = output / "sdkjs/slide/sdk-all.js"
    sdk_target.parent.mkdir(parents=True)
    sdk_target.write_bytes(presentation_sdk)
    main_sources = sorted(p for p in (ROOT / "src").rglob("*.java")
                          if "test" not in p.relative_to(ROOT / "src").parts
                          and not p.name.startswith("Test") and not p.name.endswith("Test.java"))
    service_sources = sorted(p for p in source.rglob("*.java")
                             if "office" not in p.relative_to(source).parts
                             and not p.name.startswith("Test") and not p.name.endswith("Test.java"))

    # Bootstrap the mutually dependent main and service sources together.
    # Neither pass uses old workspace classes.
    compiler = [str(java / "bin/javac"), "-g", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-sourcepath", str(output / "empty-sourcepath")]
    asm = ROOT / "WebRoot/WEB-INF/lib/truffle-api-21.2.0.jar"
    symbol_source = Path(__file__).with_name("RestoreSymbols.java").read_text()
    anchor = 'if (name.equals("com/DocSystem/websocket/office/common/g"))'
    if symbol_source.count(anchor) != 1:
        raise ValueError("Symbol restoration anchor changed")
    symbol_source = symbol_source.replace(anchor,
        'if (name.equals("com/DocSystem/websocket/office/common/a/i"))'
        ' return "com/DocSystem/websocket/office/common/NSCommon/nullable_string";\n                ' + anchor)
    staged_symbols = output / "engine-sources/RestoreSymbols.java"
    staged_symbols.write_text(symbol_source)
    with (output / "symbols.log").open("w") as log:
        subprocess.run([*compiler, "-cp", str(asm), "-d", str(output / "tools"),
                        str(staged_symbols)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
        subprocess.run([str(java / "bin/java"), "-cp", str(output / "tools") + ":" + str(asm),
                        "RestoreSymbols", str(base), str(output / "engine-symbols.jar")],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    with (output / "bootstrap.log").open("w") as log:
        subprocess.run([*compiler, "-cp", ":".join(map(str, [output / "engine-symbols.jar", *dependencies])),
                        "-d", str(output / "bootstrap"), *map(str, main_sources + service_sources)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    with (output / "engine.log").open("w") as log:
        subprocess.run([*compiler, "-cp", ":".join(map(str, [output / "bootstrap", output / "engine-symbols.jar", *dependencies])),
                        "-d", str(output / "engine-classes"), *map(str, engine_sources[:2] + staged_fonts)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    engine_overlay = {p.relative_to(output / "engine-classes").as_posix(): p.read_bytes()
                      for p in (output / "engine-classes").rglob("*.class")}
    expected_overlay = {"com/DocSystem/websocket/office/" + p.relative_to(office).with_suffix(".class").as_posix()
                        for p in engine_sources}
    if engine_overlay.keys() != expected_overlay:
        raise ValueError("Engine overlay must contain exactly the requested source classes")
    with (output / "service.log").open("w") as log:
        subprocess.run([*compiler, "-cp", ":".join(map(str, [output / "bootstrap", output / "engine-symbols.jar", *dependencies])),
                        "-d", str(output / "service-classes"), *map(str, service_sources)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)

    prefix = "com/DocSystem/websocket/"
    rebuilt = {p.relative_to(output / "service-classes").as_posix(): p.read_bytes()
               for p in (output / "service-classes").rglob("*.class")}
    with zipfile.ZipFile(output / "engine-symbols.jar") as archive:
        removed = {n for n in archive.namelist() if n.startswith(prefix)
                   and not n.startswith(prefix + "office/") and n.endswith(".class")}
        entries = {n: archive.read(n) for n in archive.namelist() if not n.endswith("/") and n not in removed}
    if not engine_overlay.keys() <= entries.keys():
        raise ValueError("Source overlay class is missing from the pinned conversion engine")
    entries.update(engine_overlay)
    for name, data in entries.items():
        if not name.endswith(".class"):
            continue
        for target in removed - rebuilt.keys():
            internal = target[:-6].encode("utf-8")
            if struct.pack(">H", len(internal)) + internal in data or b"L" + internal + b";" in data:
                raise ValueError("Retained engine references removed service class: " + name + " -> " + target)
    entries.update(rebuilt)
    # Spring's classpath scanner needs the package directory entries in the jar.
    directories = set()
    for name in entries:
        parent = Path(name).parent
        while str(parent) != ".":
            directories.add(parent.as_posix() + "/")
            parent = parent.parent
    jar = output / "mxsdoc.jar"
    with zipfile.ZipFile(jar, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name in sorted(directories):
            archive.writestr(zipfile.ZipInfo(name), b"")
        for name in sorted(entries):
            info = zipfile.ZipInfo(name)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, entries[name])
    with (output / "main.log").open("w") as log:
        subprocess.run([*compiler, "-cp", ":".join(map(str, [jar, *dependencies])),
                        "-d", str(output / "classes"), *map(str, main_sources)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    docx_guide = Path("com/DocSystem/agent/skill/docx/SKILL.md")
    guide_target = output / "classes" / docx_guide
    guide_target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / "src" / docx_guide, guide_target)
    test_source = Path(__file__).with_name("TestRunPropertySerialization.java")
    with (output / "run-properties-test.log").open("w") as log:
        subprocess.run([*compiler, "-cp", ":".join(map(str, [jar, *dependencies])),
                        "-d", str(output / "test-classes"), str(test_source)],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
        subprocess.run([str(java / "bin/java"), "-cp",
                        ":".join(map(str, [output / "test-classes", jar, output / "classes", *dependencies])),
                        "com.DocSystem.websocket.office.OOXML.BinDocxRW.TestRunPropertySerialization"],
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    report = {
        "scope": "SOURCE_COEDIT_SERVICE_WITH_RUN_PROPERTY_AND_PPT_FIDELITY_OVERLAYS",
        "conversion_engine_scope": "Binary_rPrReader, Binary_rPrWriter, FontCollection and TextFont rebuilt; remaining engine is the pinned release",
        "base_engine_sha256": BASE_SHA256,
        "built_jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
        "main_source_count": len(main_sources), "service_source_count": len(service_sources),
        "docx_guide_sha256": hashlib.sha256(guide_target.read_bytes()).hexdigest(),
        "removed_binary_service_classes": len(removed), "source_service_classes": len(rebuilt),
        "package_directory_entries": len(directories),
        "office_source": str(office),
        "engine_source_sha256": {p.relative_to(office).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                                 for p in engine_sources},
        "source_engine_classes": {n: hashlib.sha256(data).hexdigest() for n, data in sorted(engine_overlay.items())},
        "run_property_test": {"status": "PASS", "log": "run-properties-test.log"},
        "presentation_sdk": {"base_sha256": PRESENTATION_SDK_SHA256,
                             "built_sha256": hashlib.sha256(presentation_sdk).hexdigest(),
                             "path": "sdkjs/slide/sdk-all.js"},
        "presentation_source_adapter": {"sources": ["engine-sources/FontCollection.java", "engine-sources/TextFont.java"],
                                        "CXmlNode": "t.a.e", "XmlUtilsStatic": "t.a.j",
                                        "CXmlNode.GetName()": "e()", "CXmlNode.GetNodes": "b"},
        "service_source_sha256": {p.relative_to(source).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                                  for p in service_sources},
        "main_source_sha256": {p.relative_to(ROOT).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                               for p in main_sources},
        "build_input_sha256": {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                               for p in [Path(__file__), Path(__file__).with_name("RestoreSymbols.java"), test_source, asm]},
        "restored_symbols": {
            "com.DocSystem.websocket.office.common.g": "com.DocSystem.websocket.office.common.CommonBase",
            "com.DocSystem.websocket.office.q.x": "com.DocSystem.websocket.office.fontengine.CX2TFontsMaterializer",
            "com.DocSystem.websocket.office.q.x.a(String)": "ensure(String)",
            "com.DocSystem.websocket.office.common.a.a": "com.DocSystem.websocket.office.common.NSCommon.nullable",
            "com.DocSystem.websocket.office.common.a.b": "com.DocSystem.websocket.office.common.NSCommon.nullable_base",
            "com.DocSystem.websocket.office.common.a.i": "com.DocSystem.websocket.office.common.NSCommon.nullable_string"
        }
    }
    (output / "build.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps({"jar": str(jar), "classes": str(output / "classes"),
                      "service_sources": len(service_sources), "main_sources": len(main_sources),
                      "source_engine_classes": len(engine_overlay), "run_property_test": "PASS",
                      "sha256": report["built_jar_sha256"]}))


if __name__ == "__main__":
    main()
