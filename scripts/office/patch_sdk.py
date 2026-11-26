#!/usr/bin/env python3
"""Apply the pinned SDK row-history fix to a deployment copy."""

import argparse
import hashlib
from pathlib import Path

BASE_SHA256 = "c2369882f23f5b35665b092ea45b79f8e98c586c3524a6f937a45d0a57614212"
PATCHED_SHA256 = "59c0ec2fd1007b80a7483df93552320d265bc175716d2f6a6c9fe40e14155c9f"
BEFORE = b"ed.F_a(cd,function(pc){jc?pc.sJe(Db.TEc):pc.sJe(Db.knb)}),bc=sd.xA.zc.lF(bc),bc.model.Al.Qre(null,cd);else if(AscCH.Wje=="
AFTER = b"ed.F_a(cd,function(pc){jc?pc.sJe(Db.TEc):pc.sJe(Db.knb)}),a.NATIVE_EDITOR_ENJINE||(bc=sd.xA.zc.lF(bc),bc.model.Al.Qre(null,cd));else if(AscCH.Wje=="
ROWS_BEFORE = b'sd.aD||ed.Qb.Td.trigger("undoRedoAddRemoveRowCols",bc,rb,zd,jc),ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd),sd.aD&&(bc=ed.Mbh(Gd,zd,cd))&&ed.jud(bc.kc,bc.Wb,!0);else if(AscCH.mod=='
ROWS_AFTER = b'sd.aD||ed.Qb.Td.trigger("undoRedoAddRemoveRowCols",bc,rb,zd,jc),a.NATIVE_EDITOR_ENJINE||(ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd),sd.aD&&(bc=ed.Mbh(Gd,zd,cd))&&ed.jud(bc.kc,bc.Wb,!0));else if(AscCH.mod=='
TEXT_TYPE_BEFORE = b'case oi.v$f:Nf.vO(Qc.String)}else jb.xn===sf?xh='
TEXT_TYPE_AFTER = b'case oi.v$f:case oi.hKh:case oi.jKh:Nf.vO(Qc.String)}else jb.gDh===sf?Nf.IT(this.stream.fe(eg)):jb.xn===sf?xh='
FONT_PATCHES = [
    (b'this.GTc=function(Pf){var mf=this;', b'this.GTc=function(Pf){var mf=this;if(Pf.docsysFamily!=null){this.memory.ra(2);this.memory.ra(Ud.Ge);this.memory.ra(Pf.docsysFamily)}'),
    (b'this.icc=function(Pf,mf,zf){var rf=ke.Bb;', b'this.icc=function(Pf,mf,zf){var rf=ke.Bb;if(Pf===2){zf.docsysFamily=this.stream.lb();return rf}'),
    (b'bb.prototype.assign=function(Lb){this.fn=', b'bb.prototype.assign=function(Lb){this.docsysFamily=Lb.docsysFamily;this.fn='),
    (b'bb.prototype.merge=function(Lb,md,je){var Te=new bb;', b'bb.prototype.merge=function(Lb,md,je){var Te=new bb;Te.docsysFamily=this.docsysFamily!=null?this.docsysFamily:Lb.docsysFamily;'),
    (b'bb.prototype.isEqual=function(Lb){var md=this.BC==', b'bb.prototype.isEqual=function(Lb){var md=this.docsysFamily===Lb.docsysFamily&&this.BC=='),
    (b'this.Wl=this.fn+"|"+this.scheme', b'this.Wl=this.docsysFamily+"|"+this.fn+"|"+this.scheme'),
    # The full-style collaboration change serializes fonts through the property map.
    (b'bb.prototype.Nd={fn:0,scheme:1,BC:2,b:3,gn:4,$p:5,jl:6,c:7,rw:8}', b'bb.prototype.Nd={fn:0,scheme:1,BC:2,b:3,gn:4,$p:5,jl:6,c:7,rw:8,docsysFamily:9}'),
    (b'case this.Nd.rw:return this.rw}};bb.prototype.setProperty', b'case this.Nd.rw:return this.rw;case this.Nd.docsysFamily:return this.docsysFamily}};bb.prototype.setProperty'),
    (b'case this.Nd.rw:this.rw=md}};bb.prototype.ay', b'case this.Nd.rw:this.rw=md;break;case this.Nd.docsysFamily:this.docsysFamily=md}};bb.prototype.ay'),
]
PAGE_PATCHES = [
    (b'var Cg=new AscCommonExcel.nPa(this.zc,Wf.vi.length);Cg.uVf=[];',
     b'var Cg=new AscCommonExcel.nPa(this.zc,Wf.vi.length);Cg.XM.S3.docsysPaperSizeMissing=true;Cg.uVf=[];'),
    (b'rc.prototype.l4b=function(Lb){var md=this.width;',
     b'rc.prototype.l4b=function(Lb){this.docsysPaperSizeMissing=false;var md=this.width;'),
    (b'rc.prototype.YHb=function(Lb){var md=this.height;',
     b'rc.prototype.YHb=function(Lb){this.docsysPaperSizeMissing=false;var md=this.height;'),
    (b'rc.prototype.clone=function(Lb){Lb=new rc(Lb);Lb.orientation=',
     b'rc.prototype.clone=function(Lb){Lb=new rc(Lb);Lb.docsysPaperSizeMissing=this.docsysPaperSizeMissing;Lb.orientation='),
    (b'this.jNf=function(Ne){var Nf=Ne.Nla(),Cg=Ne.Lla();null!=Nf&&null!=Cg&&',
     b'this.jNf=function(Ne){var Nf=Ne.Nla(),Cg=Ne.Lla();!Ne.docsysPaperSizeMissing&&null!=Nf&&null!=Cg&&'),
]


ALIGNMENT_PATCHES = [
    (b'Ob.lHa[vd];Fd&&Fd.wLg&&++Mc}return 1<Mc?', b'Ob.lHa[vd];(Ob.flags.docsysDistributed?Ob.ywa[vd]>0:Fd&&Fd.wLg)&&++Mc}return 1<Mc?'),
    (b'(Cc=Ob.lHa[vd])&&Cc.wLg&&vd>Zb&&', b'(Ob.flags.docsysDistributed?Ob.ywa[vd]>0:(Cc=Ob.lHa[vd])&&Cc.wLg)&&vd>Zb&&'),

    (b'rc.textAlign=lc.PUg(Fc.Lz)}return rc};', b'rc.textAlign=lc.PUg(Fc.Lz);rc.docsysDistributed=Fc.docsysHorizontal===2;rc.docsysFill=Fc.docsysHorizontal===3;if(rc.docsysFill){rc.Inb=false;rc.xAc=false;rc.textAlign=AscCommon.Rq}if(Fc.Lz===AscCommon.a6d)rc.textAlign=AscCommon.vw}return rc};'),
    (b'lc.textAlign=this.textAlign;lc.mLg=this.mLg;return lc};', b'lc.textAlign=this.textAlign;lc.docsysDistributed=this.docsysDistributed;lc.docsysFill=this.docsysFill;lc.mLg=this.mLg;return lc};'),
    (b'if(Cb!==AscCommon.jU||Ab===Ob.lines.length-1)return 0;', b'if(Cb!==AscCommon.jU||Ab===Ob.lines.length-1&&!Ob.flags.docsysDistributed)return 0;'),

    (b'this.Lz=Lb.Lz;this.XI=Lb.XI;', b'this.docsysApplyAlignment=Lb.docsysApplyAlignment==null?null:Lb.docsysApplyAlignment;this.docsysHorizontal=Lb.docsysHorizontal==null?null:Lb.docsysHorizontal;this.docsysReadingOrder=Lb.docsysReadingOrder==null?null:Lb.docsysReadingOrder;this.Lz=Lb.Lz;this.XI=Lb.XI;'),
    (b'zc.prototype.Nd={Lz:0,XI:1,VS:2,BE:3,angle:4,uL:5,wrap:6}', b'zc.prototype.Nd={Lz:0,XI:1,VS:2,BE:3,angle:4,uL:5,wrap:6,docsysHorizontal:7,docsysReadingOrder:8,docsysApplyAlignment:9}'),
    (b'this.Wl=this.Lz+"|"+this.XI', b'this.Wl=this.docsysApplyAlignment+"|"+this.docsysHorizontal+"|"+this.docsysReadingOrder+"|"+this.Lz+"|"+this.XI'),
    (b'zc.prototype.merge=function(Lb){var md=ac.jf,je=new zc;', b'zc.prototype.merge=function(Lb){var md=ac.jf,je=new zc;je.docsysApplyAlignment=this.docsysApplyAlignment!=null?this.docsysApplyAlignment:Lb.docsysApplyAlignment;je.docsysHorizontal=this.Lz!==md.Lz?this.docsysHorizontal:Lb.docsysHorizontal;je.docsysReadingOrder=this.docsysReadingOrder!=null?this.docsysReadingOrder:Lb.docsysReadingOrder;'),
    (b'zc.prototype.F0c=function(Lb){var md=new zc(this),je=!0;', b'zc.prototype.F0c=function(Lb){var md=new zc(this),je=!0;this.docsysApplyAlignment==Lb.docsysApplyAlignment?md.docsysApplyAlignment=null:je=!1;this.docsysHorizontal==Lb.docsysHorizontal?md.docsysHorizontal=null:je=!1;this.docsysReadingOrder==Lb.docsysReadingOrder?md.docsysReadingOrder=null:je=!1;'),
    (b'zc.prototype.isEqual=function(Lb){return this.Lz==Lb.Lz', b'zc.prototype.isEqual=function(Lb){return this.docsysApplyAlignment==Lb.docsysApplyAlignment&&this.docsysHorizontal==Lb.docsysHorizontal&&this.docsysReadingOrder==Lb.docsysReadingOrder&&this.Lz==Lb.Lz'),
    (b'zc.prototype.wK=function(Lb){switch(Lb){', b'zc.prototype.wK=function(Lb){switch(Lb){case this.Nd.docsysApplyAlignment:return this.docsysApplyAlignment;case this.Nd.docsysHorizontal:return this.docsysHorizontal;case this.Nd.docsysReadingOrder:return this.docsysReadingOrder;'),
    (b'zc.prototype.setProperty=function(Lb,md){switch(Lb){', b'zc.prototype.setProperty=function(Lb,md){switch(Lb){case this.Nd.docsysApplyAlignment:this.docsysApplyAlignment=md;break;case this.Nd.docsysHorizontal:this.docsysHorizontal=md;break;case this.Nd.docsysReadingOrder:this.docsysReadingOrder=md;break;'),
    (b'function(Lb){this.Lz=Lb};zc.prototype.cgg=', b'function(Lb){this.docsysHorizontal=null;this.Lz=Lb};zc.prototype.cgg='),
    (b'this.LSd=function(zf,rf){var $f=ke.Bb;if(Lc.bNb==zf)switch(this.stream.lb()){', b'this.LSd=function(zf,rf){var $f=ke.Bb;if(zf===3){rf.docsysReadingOrder=this.stream.$d();return $f}if(Lc.bNb==zf){var value=this.stream.lb();rf.docsysHorizontal=value>=1&&value<=3?value:null;switch(value){'),
    (b'case 8:rf.Lz=AscCommon.a6d}else Lc.csa==zf?', b'case 8:rf.Lz=AscCommon.a6d}}else Lc.csa==zf?'),
    (b'case AscCommon.a6d:mf=8}this.memory.ra(Lc.bNb);', b'case AscCommon.a6d:mf=8}if(Pf.docsysHorizontal!=null)mf=Pf.docsysHorizontal;this.memory.ra(Lc.bNb);'),
    (b'this.e1d=function(Pf){if(null!=Pf.Lz){', b'this.e1d=function(Pf){if(Pf.docsysReadingOrder!=null){this.memory.ra(3);this.memory.ra(Ud.zh);this.memory.$a(Pf.docsysReadingOrder)}if(null!=Pf.Lz){'),
    (b'var md=Lb.horizontal;if(d!==md){var je=-1;', b'var md=Lb.horizontal;if(d!==md){this.docsysHorizontal=["center","continuous","distributed","fill"].indexOf(md);if(this.docsysHorizontal<1)this.docsysHorizontal=null;var je=-1;'),
    (b'md=Lb.textRotation;d!==md&&(this.angle=md-0);', b'md=Lb.readingOrder;d!==md&&(this.docsysReadingOrder=md-0);md=Lb.textRotation;d!==md&&(this.angle=md-0);'),
    # Keep the XF inheritance bit on the alignment object before it is interned.
    (b'Jg.align&&(Jg.align=yb.Nvb(Jg.align));for(rf=\n0;rf<zf.Vaa.length;++rf)Jg=zf.Vaa[rf],Jg.align&&(Jg.align=yb.Nvb(Jg.align));',
     b'Jg.nEa!=null&&!Jg.align&&(Jg.align=new AscCommonExcel.jf),Jg.align&&(Jg.align.docsysApplyAlignment=Jg.nEa,Jg.align=yb.Nvb(Jg.align));for(rf=\n0;rf<zf.Vaa.length;++rf)Jg=zf.Vaa[rf],Jg.nEa!=null&&!Jg.align&&(Jg.align=new AscCommonExcel.jf),Jg.align&&(Jg.align.docsysApplyAlignment=Jg.nEa,Jg.align=yb.Nvb(Jg.align));'),
    (b'Wf.nEa=null!=Wf.TVc||null,Wf.uU=', b'Wf.nEa=bf.align&&bf.align.docsysApplyAlignment!=null?bf.align.docsysApplyAlignment:null!=Wf.TVc||null,Wf.uU='),
    # A format change applies the new local alignment. Value edits never touch this flag.
    (b'Ze.call(qf.align,md),qf.align=Gc.Nvb(qf.align)', b'Ze.call(qf.align,md),qf.align.docsysApplyAlignment===false&&Te.gh!==md&&(qf.align.docsysApplyAlignment=true),qf.align=Gc.Nvb(qf.align)'),
    # Fill is a layout repetition of the complete formatted value, never a cell value edit.
    (b'Bd=bc.Lz;$d=Lc.PUg(Bd);bd=Xb.Inb||Xb.xAc||Db||Dc.Wnh(zd)?',
     b'Bd=Xb.docsysFill?AscCommon.Rq:bc.Lz;$d=Lc.PUg(Bd);bd=Xb.docsysFill||Xb.Inb||Xb.xAc||Db||Dc.Wnh(zd)?'),
    (b'this.jbi(bb)}return this.iQg()};Ga.prototype.ybh=',
     b'this.jbi(bb)}if(this.flags&&this.flags.docsysFill&&Number.isFinite(bb)&&this.U8.length){var width=this.xBe(0,this.U8.length-1);if(width>0){var count=Math.floor(bb/width),text=this.U8,widths=this.ywa.slice(),props=this.lHa.slice();for(var repeat=1;repeat<count;repeat++){var offset=this.U8.length;this.U8+=text;this.ywa=this.ywa.concat(widths);for(var pos=0;pos<props.length;pos++)if(props[pos])this.lHa[offset+pos]=props[pos].clone()}this.lines=[]}}return this.iQg()};Ga.prototype.ybh='),
    (b'pc.WTg-=1.5}Db=this.mEh(lc,rc);Db.state=',
     b'pc.WTg-=1.5}if($d===AscCommon.a6d&&!ed&&!Xb.ktg()){var end=lc;for(var next=lc+1;next<this.yv;next++){var adjacent=this.fUa(next,rc);if(!adjacent.Tka()||adjacent.$K()||adjacent.uCa()||adjacent.JHa().Lz!==AscCommon.a6d)break;end=next}Bd.xZg=0;Bd.X0g=end-lc;Bd.maxWidth=this.io(end+1)-this.io(lc)}Db=this.mEh(lc,rc);Db.state='),
    (b'Bd=Db||Xb.Inb||Xb.xAc?{maxWidth:', b'Bd=Xb.docsysFill||Db||Xb.Inb||Xb.xAc?{maxWidth:'),
    # Center only across consecutive empty cells carrying the same alignment declaration.
    (b'var jc=this.fUa(Fc,Hc);if(!1!==this.model.f5b().PQe()||',
     b'var jc=this.fUa(Fc,Hc),centerEnd=bc.m$d===AscCommon.a6d&&!bc.angle&&!bc.flags.ktg()?Fc+bc.zJe:Fc;if(!1!==this.model.f5b().PQe()||'),
    (b'var Sd=zd?Math.min(Zd.Za,this.yv-1):Math.min(Xb,Fc+bc.zJe),',
     b'var Sd=zd?Math.min(Zd.Za,this.yv-1):Math.min(Xb,Math.max(centerEnd,Fc+bc.zJe)),'),
    (b'Kb=zd?he:Ed+this.c$(Fc)-1;he=this.hQg(',
     b'Kb=zd?he:centerEnd>Fc?this.io(centerEnd+1)-rb-1:Ed+this.c$(Fc)-1;he=this.hQg('),
    (b'case AscCommon.vw:case AscCommon.UVc:return Asc.round(.5*',
     b'case AscCommon.a6d:case AscCommon.vw:case AscCommon.UVc:return Asc.round(.5*'),
]


BORDER_PATCHES = [
    # Parsed sides start without a color. The renderer already resolves null to automatic black.
    (b'new AscCommonExcel.hp;Jg=this.wa.Va(rf,function(Ne,Nf){return sf.gna',
     b'new AscCommonExcel.hp;eg.qe.c=eg.t.c=eg.r.c=eg.b.c=eg.d.c=eg.nA.c=eg.iv.c=null;Jg=this.wa.Va(rf,function(Ne,Nf){return sf.gna'),
    (b'new AscCommonExcel.hp;Jg=this.wa.Va(rf,function(xh,Ph){return sf.gna',
     b'new AscCommonExcel.hp;eg.qe.c=eg.t.c=eg.r.c=eg.b.c=eg.d.c=eg.nA.c=eg.iv.c=null;Jg=this.wa.Va(rf,function(xh,Ph){return sf.gna'),
    (b'else rc.va==zf?$f.c=Qa(this.wa,rf):Jg=ke.Cb;',
     b'else if(rc.va==zf){$f.c=Qa(this.wa,rf);if($f.c==null)$f.docsysColorSource=-2}else if(zf===2){$f.docsysColorSource=this.stream.$d();$f.c=null}else Jg=ke.Cb;'),
    (b'db.prototype.Nd={jl:0,c:1};', b'db.prototype.Nd={jl:0,c:1,docsysColorSource:2};'),
    (b'this.Wl=this.jl+";"+this.w+";"+Lb', b'this.Wl=this.jl+";"+this.w+";"+Lb+";"+this.docsysColorSource'),
    (b'return this.jl===Lb.jl&&Oe.isEqual(this.c,Lb.c,md)', b'return this.jl===Lb.jl&&this.docsysColorSource===Lb.docsysColorSource&&Oe.isEqual(this.c,Lb.c,md)'),
    (b'this.jl=Lb.jl,this.w=Lb.w,this.c=Lb.c)', b'this.jl=Lb.jl,this.w=Lb.w,this.c=Lb.c,this.docsysColorSource=Lb.docsysColorSource)'),
    (b'db.prototype.wK=function(Lb){switch(Lb){case this.Nd.jl:return this.jl;case this.Nd.c:return this.c',
     b'db.prototype.wK=function(Lb){switch(Lb){case this.Nd.jl:return this.jl;case this.Nd.c:return this.c;case this.Nd.docsysColorSource:return this.docsysColorSource'),
    (b'db.prototype.setProperty=function(Lb,md){switch(Lb){case this.Nd.jl:this.Pk(md);break;case this.Nd.c:this.c=md',
     b'db.prototype.setProperty=function(Lb,md){switch(Lb){case this.Nd.jl:this.Pk(md);break;case this.Nd.c:this.c=md;break;case this.Nd.docsysColorSource:this.docsysColorSource=md'),
    (b'"color"===Lb?this.c=AscCommon.bUb(md):je=null;', b'"color"===Lb?(this.c=AscCommon.bUb(md),this.docsysColorSource=void 0):je=null;'),
    (b'Jh.phc!==zf&&(this.memory.ra(rc.va),this.memory.ra(Ud.Ij),this.ma.$k(function(){mf.ma.X0(Pf.c)}))',
     b'Jh.phc!==zf&&((Pf.c!=null||Pf.docsysColorSource===-2)&&(this.memory.ra(rc.va),this.memory.ra(Ud.Ij),this.ma.$k(function(){mf.ma.X0(Pf.c)})),(Pf.docsysColorSource===-1||Pf.docsysColorSource===64)&&(this.memory.ra(2),this.memory.ra(Ud.zh),this.memory.$a(Pf.docsysColorSource)))'),
]


def patched_cell_sdk(content):
    digest = hashlib.sha256(content).hexdigest()
    if digest == PATCHED_SHA256:
        return content
    if digest != BASE_SHA256 or any(content.count(anchor) != 1 for anchor in [BEFORE, ROWS_BEFORE, TEXT_TYPE_BEFORE, *[p[0] for p in FONT_PATCHES + PAGE_PATCHES + ALIGNMENT_PATCHES + BORDER_PATCHES]]):
        raise ValueError("Office cell SDK does not match the pinned 7.0.1 build 37 artifact")
    # The native file converter has no workbook view. Keep model/history replay,
    # but skip only browser row-layout/comment view updates, as neighboring cases do.
    result = content.replace(BEFORE, AFTER).replace(ROWS_BEFORE, ROWS_AFTER).replace(TEXT_TYPE_BEFORE, TEXT_TYPE_AFTER)
    for before, after in FONT_PATCHES + PAGE_PATCHES + ALIGNMENT_PATCHES + BORDER_PATCHES:
        result = result.replace(before, after)
    if hashlib.sha256(result).hexdigest() != PATCHED_SHA256:
        raise ValueError("Patched Office cell SDK digest mismatch")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sdk", type=Path, help="Deployment copy of sdkjs/cell/sdk-all.js")
    args = parser.parse_args()
    args.sdk.write_bytes(patched_cell_sdk(args.sdk.read_bytes()))
    print("Office cell row-history patch: " + PATCHED_SHA256)
