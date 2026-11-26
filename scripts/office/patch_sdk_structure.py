#!/usr/bin/env python3
"""Make worksheet structure history replayable by the native snapshot converter.

The converter replays co-editing changes without a workbook view. Several worksheet
history branches update only view caches after the model change; skip those view
calls in the native engine, and apply frozen panes to the model directly.
Applied after patch_sdk.patched_cell_sdk, so each anchor must occur exactly once.
"""

import sys
from pathlib import Path

NATIVE = b"a.NATIVE_EDITOR_ENJINE"

STRUCTURE_PATCHES = [
    # Restore the original column definitions after the native inverse shift.
    (b"A$f:function(Ib,Qb){var Sb=this.JHb(Ib);",
     b"docsysRestoreColumns:function(name,saved){var table=this.JHb(name);table.aS();table.Vo=saved.Vo;table.ac=saved.ac;table.Wi=saved.Wi;table.Ip=saved.Ip;table.LJ();this.Hb.Td.trigger('changeRefTablePart',table);this.Zcb(table.ac,table,null,!0);this.jmb(null,AscCH.Rmh,{Zga:table.ac,displayName:name,IFc:table.clone(null)})},A$f:function(Ib,Qb){var Sb=this.JHb(Ib);"),
    (b"case AscCH.Rmh:this.A$f(Qb.displayName,Qb.moveTo);break;",
     b"case AscCH.Rmh:Qb.IFc?this.docsysRestoreColumns(Qb.displayName,Qb.IFc):this.A$f(Qb.displayName,Qb.moveTo);break;"),
    # Table column tag 6 is already emitted by the SDK and understood by the converter.
    (b"ic.VW==mf?(mf=this.stream.fe(zf),this.Pc.HFc.push({Ll:mf,xp:rf,ec:this.ec})):ic.ZIc==mf?",
     b"ic.VW==mf?(mf=this.stream.fe(zf),this.Pc.HFc.push({Ll:mf,xp:rf,ec:this.ec})):ic.Z8a==mf?rf.Z8a=this.stream.fe(zf):ic.ZIc==mf?"),
    # Removing a table totals row can shrink its filter twice in the native model.
    (b'!0===Sb&&Rb.mwd(Dc);break;case mb.Y0g:',
     b'!0===Sb&&Rb.mwd(Dc);Rb.Wi&&Rb.Wi.gvd(Rb.Tfg());break;case mb.Y0g:'),
    # Reuse an empty totals destination instead of shifting its formatting down.
    (b'this.gTf(Rb.ac)||Dc.dic(Rb.ac,new AscCommon.nl(1,0))?this.qCc(Pb,0)&&(vd=nd=!0',
     b'(this.qCc(Pb,0)||this.gTf(Rb.ac)||Dc.dic(Rb.ac,new AscCommon.nl(1,0)))?this.qCc(Pb,0)&&(vd=nd=!0'),
    # A removed pivot can leave a cache listener until the next save. When its
    # table is then removed, the old structured reference no longer resolves.
    (b'if(a.oxi().uhb()&&(a=this.ekh())&&a.ec)',
     b'if(a.oxi()&&a.oxi().uhb()&&(a=this.ekh())&&a.ec)'),
    # Preserve the existing XLSX visibility enum in the native sheet model.
    # Worksheet history already serializes both boolean and numeric values.
    (b"Cb.prototype.FD=function(){return!0===this.tga}",
     b"Cb.prototype.FD=function(){return!!this.tga}"),
    (b"1==this.tga&&this.yB()==Gc.yB()",
     b"this.FD()&&this.yB()==Gc.yB()"),
    (b"case Bi.nLg:Ne.tga=!0;",
     b"case Bi.nLg:Ne.tga=2;"),
    (b"1==Ne.tga?this.memory.ra(Bi.$we):this.memory.ra(Bi.axe)",
     b"this.memory.ra(Ne.tga===2?Bi.nLg:Ne.tga?Bi.$we:Bi.axe)"),
    # Conditional-format property changes also replay in the headless converter.
    (b"if(a.Asc.editor.zc&&ed){var sd=this.zc.xA.cj;if((ed=ed.HDc(Db.id))",
     b"if(ed){var sd=this.zc.xA.cj;if((ed=ed.HDc(Db.id))"),
    # A chart imported with both axes in the same position can have only one
    # axis in the layout calculation. Use the labels of axes that exist.
    (b"Rb.labels&&!Rb.Zm&&(Qc>=Rb.labels.x?",
     b"Rb&&Rb.labels&&!Rb.Zm&&(Qc>=Rb.labels.x?"),
    (b"Cc.labels&&!Cc.Zm&&(Cc.labels.y+Cc.labels.bb>=Pb?",
     b"Cc&&Cc.labels&&!Cc.Zm&&(Cc.labels.y+Cc.labels.bb>=Pb?"),
    # Signed drawing history must keep negative integers when saving or replaying a chart.
    (b"Sb=AscFormat.fb(Dc)?Dc+.5>>0:d;nd=AscFormat.fb(nd)?nd+.5>>0:\nd;AscDFH.$j",
     b"Sb=AscFormat.fb(Dc)?Math.round(Dc):d;nd=AscFormat.fb(nd)?Math.round(nd):d;AscDFH.$j"),
    # Building a view must not overwrite an imported default row height.
    (b"this.PD.UV&&!this.PD.UV.ofb()&&(this.PD.UV.wb=Kb)",
     b"this.PD.UV&&!this.PD.UV.ofb()&&null==this.PD.UV.wb&&(this.PD.UV.wb=Kb)"),
    # Comment history normally dispatches through a workbook view. The native
    # save converter has only the worksheet model and the same comment handler.
    (b"Qc.prototype.p3=function(rb,Db,bc,jc){var ed=null==bc?this.zc:this.zc.lF(bc);var sd=a.Asc.editor;",
     b"Qc.prototype.p3=function(rb,Db,bc,jc){var ed=null==bc?this.zc:this.zc.lF(bc);"
     b"if(a.NATIVE_EDITOR_ENJINE&&null!=bc&&ed){var handler=new AscCommonExcel.WLg({model:ed});"
     b"if(!jc&&rb===AscCH.Vmh&&!Db.i0&&!Db.coords){Db.coords=new AscCommonExcel.kCe;Db.coords.Uc=Db.Uc;Db.coords.bd=Db.bd}"
     b"if(jc)handler.Vl(rb,Db);else handler.uh(rb,Db);"
     b"if(rb===AscCH.XIb){var note=handler.s1b(Db.from.pG());if(note&&!note.k0a){note.coords=note.coords||new AscCommonExcel.kCe;note.coords.Uc=note.Uc;note.coords.bd=note.bd}}"
     b"return}var sd=a.Asc.editor;"),
    # A structural replay point can name a sheet that is now hidden. Keep a
    # visible active sheet in the peer model and in the native save output.
    (b"Kb=this.lF(Kb);this.setActive(Kb.yB())};zc.prototype.pkc=",
     b"Kb=this.lF(Kb);if(Kb&&!Kb.FD())this.setActive(Kb.yB())};zc.prototype.pkc="),
    (b"this.memory.$a(this.zc.Rpa))};this.EKf=",
     b"this.memory.$a(this.zc.AI()&&!this.zc.AI().FD()?this.zc.Rpa:this.zc.pce(0).yB()))};this.EKf="),
    # Column width/visibility range invalidation.
    (b"bc=sd.xA.zc.lF(bc);bc.model.Al.Qre(new Asc.Range(0,Gd,ed.yv-1,Bd))",
     NATIVE + b"||(bc=sd.xA.zc.lF(bc),bc.model.Al.Qre(new Asc.Range(0,Gd,ed.yv-1,Bd)))"),
    # Insert/delete whole columns.
    (b'sd.aD||ed.Qb.Td.trigger("undoRedoAddRemoveRowCols",bc,rb,zd,jc),ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd),sd.aD&&(bc=ed.Mbh(Gd,zd,cd))&&ed.jud(bc.kc,bc.Wb,!0);',
     b'sd.aD||ed.Qb.Td.trigger("undoRedoAddRemoveRowCols",bc,rb,zd,jc),' + NATIVE
     + b'||(ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd),sd.aD&&(bc=ed.Mbh(Gd,zd,cd))&&ed.jud(bc.kc,bc.Wb,!0));'),
    # Shift cells right/left.
    (b"(zd.R5d(),cd=!0,Gd=lc.Llb):(zd.sbe(),cd=!1,Gd=rc.WDb);ed=sd.xA.zc.lF(bc);ed.YO.N2b(cd,Gd,zd.Gb)}",
     b"(zd.R5d(),cd=!0,Gd=lc.Llb):(zd.sbe(),cd=!1,Gd=rc.WDb);" + NATIVE + b"||(ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd.Gb))}"),
    # Shift cells down/up.
    (b"(zd.sCc(),cd=!0,Gd=lc.rYa):(zd.Mvd(),cd=!1,Gd=rc.TGb),ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd.Gb);",
     b"(zd.sCc(),cd=!0,Gd=lc.rYa):(zd.Mvd(),cd=!1,Gd=rc.TGb)," + NATIVE + b"||(ed=sd.xA.zc.lF(bc),ed.YO.N2b(cd,Gd,zd.Gb));"),
    # Sort: the model permutation is already applied; only the view filter cache follows.
    # Replay the formula rebase with the permutation. Separate cell history
    # would write the already-rebased formula into the old row before replay.
    (b"ye=this.Hb.Fi(Kb.ya,Kb.za,Kb.Wa,Kb.Za);(sc?ye.IHb:ye.Vy).apply(ye,",
     b"Uc.pv();ye=this.Hb.Fi(Kb.ya,Kb.za,Kb.Wa,Kb.Za);(sc?ye.IHb:ye.Vy).apply(ye,"),
    (b"qf.Uc=Gf);Ze.Qb.Dh.dta(qf)}}]);var je;if(sc)",
     b"qf.Uc=Gf);Ze.Qb.Dh.dta(qf)}}]);Uc.St();var je;if(sc)"),
    (b"ac=[];if(0==this.Hb.Qb.qo&&(0==this.Hb.Qb.mr||this.Hb.Qb.aD)){Uc.ny=!0;od=this.Hb.FI.get(this.Gb)",
     b"ac=[];if(0==this.Hb.Qb.qo&&(0==this.Hb.Qb.mr||this.Hb.Qb.aD||a.NATIVE_EDITOR_ENJINE)){Uc.ny=!0;od=this.Hb.FI.get(this.Gb)"),
    (b"if(0==this.Hb.Qb.qo&&(0==this.Hb.Qb.mr||this.Hb.Qb.aD)){Uc.ny=!0;if(0<ac.length)",
     b"if(0==this.Hb.Qb.qo&&(0==this.Hb.Qb.mr||this.Hb.Qb.aD||a.NATIVE_EDITOR_ENJINE)){Uc.ny=!0;if(0<ac.length)"),
    (b"zd.VBe(Gd,Bd,rb);ed=sd.xA.zc.lF(bc);ed.model.Al.ZDi(Gd)}",
     b"zd.VBe(Gd,Bd,rb);" + NATIVE + b"||(ed=sd.xA.zc.lF(bc),ed.model.Al.ZDi(Gd))}"),
    # Move range.
    (b"ed.PBe(Gd,Bd,cd,Zd),ed=sd.xA.zc.lF(bc),jc&&ed.model.Al.ABe(Bd),ed.model.Al.Qre(Bd),ed.model.Al.Qre(Gd);",
     b"ed.PBe(Gd,Bd,cd,Zd)," + NATIVE + b"||(ed=sd.xA.zc.lF(bc),jc&&ed.model.Al.ABe(Bd),ed.model.Al.Qre(Bd),ed.model.Al.Qre(Gd));"),
    # Frozen panes: the view setter is the only writer; replay the model pane natively.
    (b"else if(AscCH.cnh===rb)ed=sd.xA.zc.lF(bc),sd=jc?Db.from:Db.to,cd=0<sd.ya?zd.b6(bc,sd.ya-1):null,bc=0<sd.za?zd.rba(bc,sd.za-1):null,null!==cd&&cd!==sd.ya-1?cd++:cd=sd.ya,null!==bc&&bc!==sd.za-1?bc++:bc=sd.za,ed.jud(bc,cd,!0);",
     b"else if(AscCH.cnh===rb)" + NATIVE + b"?(sd=jc?Db.from:Db.to,0===sd.za&&0===sd.ya?ed.f5b().Nba=null:(ed.f5b().Nba=new AscCommonExcel.rQe).wq=new AscCommon.ODb(sd.ya,sd.za,0))"
     + b":(ed=sd.xA.zc.lF(bc),sd=jc?Db.from:Db.to,cd=0<sd.ya?zd.b6(bc,sd.ya-1):null,bc=0<sd.za?zd.rba(bc,sd.za-1):null,null!==cd&&cd!==sd.ya-1?cd++:cd=sd.ya,null!==bc&&bc!==sd.za-1?bc++:bc=sd.za,ed.jud(bc,cd,!0));"),
    # Autofilter creation looks up the sheet view only to shift table rows on screen.
    # Filter replay rebases the button address only in a live collaboration session.
    (b'if(jc=Db.YRb?Db.YRb:Db,jc.kMa!==d){var zd=jc.kMa.split("af")[0]',
     b'if(jc=Db.YRb?Db.YRb:Db,sd&&jc.kMa!==d){var zd=jc.kMa.split("af")[0]'),
    # Header and footer margins use the same worksheet history as the other margins.
    (b'lc.prototype.I7d=function(Lb){this.header=Lb};lc.prototype.H7d=function(Lb){this.Wea=Lb}',
     b'lc.prototype.I7d=function(Lb){var md=this.header;this.header=Lb;if(this.ec&&bd.dj()&&md!==Lb)bd.ia(AscCommonExcel.Ita,13,this.ec.Cd(),null,new pc(md,Lb))};'
     b'lc.prototype.H7d=function(Lb){var md=this.Wea;this.Wea=Lb;if(this.ec&&bd.dj()&&md!==Lb)bd.ia(AscCommonExcel.Ita,14,this.ec.Cd(),null,new pc(md,Lb))}'),
    (b'case AscCH.LXg:sd.M7d(Db)}this.zc.xA.YPe(bc)',
     b'case AscCH.LXg:sd.M7d(Db);break;case 13:zd.I7d(Db);break;case 14:zd.H7d(Db);break;'
     b'case 15:sd.docsysSetPaperSizeMissing(Db)}this.zc.xA.YPe(bc)'),
    # An explicit A4 and the editor's unspecified default have the same dimensions.
    (b'rc.prototype.l4b=function(Lb){this.docsysPaperSizeMissing=false;',
     b'rc.prototype.docsysSetPaperSizeMissing=function(Lb){var md=this.docsysPaperSizeMissing===true;this.docsysPaperSizeMissing=Lb;'
     b'if(this.ec&&bd.dj()&&md!==Lb)bd.ia(AscCommonExcel.Ita,15,this.ec.Cd(),null,new pc(md,Lb))};'
     b'rc.prototype.l4b=function(Lb){this.docsysSetPaperSizeMissing(false);'),
    (b'rc.prototype.YHb=function(Lb){this.docsysPaperSizeMissing=false;',
     b'rc.prototype.YHb=function(Lb){this.docsysSetPaperSizeMissing(false);'),
    (b'"Print_Area"===$f[sf].Fa&&null!=$f[sf].Sga',
     b'("Print_Area"===$f[sf].Fa||"Print_Titles"===$f[sf].Fa)&&null!=$f[sf].Sga'),
    (b"Rb=Asc.editor.zc.Qf(Mc.yB()),yc=Mc.Qb.qo||Mc.Qb.mr;",
     b"Rb=Asc.editor.zc?Asc.editor.zc.Qf(Mc.yB()):null,yc=Mc.Qb.qo||Mc.Qb.mr;"),
    (b"pd.sCc();Rb.YO.N2b(!0,eb.rYa,pd.Gb);Mc.Duc(!0,eb.rYa,pd.Gb,!0)}pd=new Asc.Range(Fb.za,Fb.ya+1,Fb.Za,Fb.Wa);Mc.PBe(Zb,pd);Rb.YO.PWh(Zb,pd)",
     b"pd.sCc();Rb&&Rb.YO.N2b(!0,eb.rYa,pd.Gb);Mc.Duc(!0,eb.rYa,pd.Gb,!0)}pd=new Asc.Range(Fb.za,Fb.ya+1,Fb.Za,Fb.Wa);Mc.PBe(Zb,pd);Rb&&Rb.YO.PWh(Zb,pd)"),
    (b"pd.sCc(),Rb.YO.N2b(!0,eb.rYa,pd.Gb),Mc.Duc(!0,eb.rYa,pd.Gb,!0))",
     b"pd.sCc(),Rb&&Rb.YO.N2b(!0,eb.rYa,pd.Gb),Mc.Duc(!0,eb.rYa,pd.Gb,!0))"),
    # Table-name generation asks the collaboration manager, which the converter lacks.
    (b'KEe:function(){var Kb="";this.zc.xA.cj.sCa()&&',
     b'KEe:function(){var Kb="";this.zc.xA.cj&&this.zc.xA.cj.sCa()&&'),
    # Drawing (chart/shape) insertion looks for the sheet's drawing view; fall back to the model.
    (b"(function(a,d){function w(bb,La,Oa,Wa,gb){Wa=Asc.editor.zc.hra;",
     b"(function(a,d){function w(bb,La,Oa,Wa,gb){Wa=Asc.editor.zc?Asc.editor.zc.hra:[];"),
    # Protection history must replay in the file converter without a workbook view.
    (b"if(a.Asc.editor.zc&&bc){var ed=bc.UG;", b"if(bc){var ed=bc.UG;"),
    (b'jc&&bc.UG&&bc.UG.OYe()&&(bc.UG=null);this.zc.Td.trigger("asc_onChangeProtectWorksheet",bc.index)',
     b'bc.UG&&bc.UG.OYe()&&(bc.UG=null);a.Asc.editor.zc&&this.zc.Td.trigger("asc_onChangeProtectWorksheet",bc.index)'),
    (b"if(a.Asc.editor.zc&&bc){var ed=bc.fra;", b"if(bc){var ed=bc.fra;"),
    # Empty and absent workbook protection are distinct. Journal presence in the native history too.
    (b'a.AscCH.UXg=34;', b'a.AscCH.UXg=34;a.AscCH.docsysWorkbookProtectionPresence=35;'),
    (b'zc.prototype.Llh=function(Kb)',
     b'zc.prototype.docsysSetWorkbookProtection=function(value){'
     b'var present=!!this.fra,next=!!value,book=this;'
     b'function presence(){Uc.ia(AscCommonExcel.INh,AscCH.docsysWorkbookProtectionPresence,null,null,new AscCommonExcel.XSc(null,present,next));}'
     b'if(next&&!present)presence();'
     b'if(present||next)this.gth(value||new a.Asc.U7b,true);'
     b'if(present&&!next){presence();book.fra=null;}'
     b'};zc.prototype.Llh=function(Kb)'),
    (b'case AscCH.UXg:ed.bth(Db)}bc.Td.trigger("asc_onChangeProtectWorkbook")',
     b'case AscCH.UXg:ed.bth(Db);break;case AscCH.docsysWorkbookProtectionPresence:if(!Db)bc.fra=null}'
     b'a.Asc.editor.zc&&bc.Td.trigger("asc_onChangeProtectWorkbook")'),
    # Select-unlocked uses s6a in the model and tag 19 in the wire format.
    (b"null!=Ne.cte&&(this.memory.ra(Hg.nWd),this.memory.ra(Ud.Ge),\nthis.memory.jb(Ne.cte))",
     b"null!=Ne.s6a&&(this.memory.ra(Hg.nWd),this.memory.ra(Ud.Ge),this.memory.jb(Ne.s6a))"),
    (b"Hg.nWd==sf?Ne.cte=this.stream.gb()", b"Hg.nWd==sf?Ne.s6a=this.stream.gb()"),
]


SHEET_TAB_PATCHES = [
    (b"Jf.FD()&&Dd.push({index:Ue,name:Jf.Si()})",
     b"Jf.tga===true&&Dd.push({index:Ue,name:Jf.Si()})"),
    (b'yd.prototype.NCe=function(qd){if("number"===typeof qd){',
     b'yd.prototype.NCe=function(qd){if("number"===typeof qd&&this.fk.Qf(qd).tga!==2){'),
    (b"this.UHh()<=this.LHh().length+qd.length",
     b"this.fk.vi.filter(function(sheet){return !sheet.FD()}).length<=qd.length"),
]


def apply_patches(content, patches):
    for before, after in patches:
        if content.count(after) == 1 and content.count(before) == 0:
            continue
        if content.count(before) != 1:
            raise ValueError("Office cell SDK structure anchor is missing or ambiguous: " + before[:60].decode())
        content = content.replace(before, after)
    return content


def patched_structure_sdk(content):
    return apply_patches(content, STRUCTURE_PATCHES)


def patched_sheet_tabs(content):
    return apply_patches(content, SHEET_TAB_PATCHES)


if __name__ == "__main__":
    target = Path(sys.argv[1])
    target.write_bytes(patched_structure_sdk(target.read_bytes()))
