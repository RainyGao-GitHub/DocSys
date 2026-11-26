// Executed in the real converter's native SDK after opening Editor.bin.
var fidelityOpen = NativeOpenFileData;
NativeOpenFileData = function () {
    fidelityOpen.apply(this, arguments);
    var deck = Api.Ea.Ua;
    if (deck.Le.length < 2) throw new Error('Fixture needs two slides');
    var scheme = deck.Le[0].Rs.ns.gq.eg.bn;
    var collection = scheme.mJ;
    if (!collection.docsysScriptFonts || !collection.docsysScriptFonts.length)
        throw new Error('Script fonts were not parsed');
    var copied = scheme.mb();
    copied.mJ.docsysScriptFonts[0].typeface = 'Copy independence';
    if (collection.docsysScriptFonts[0].typeface === 'Copy independence')
        throw new Error('Theme copy aliases script fonts');
    var changed = false;
    for (var i = 0; i < collection.docsysScriptFonts.length; i++) {
        if (collection.docsysScriptFonts[i].script === 'Hans') {
            collection.docsysScriptFonts[i].typeface = 'Noto Sans CJK SC';
            changed = true;
        }
    }
    if (!changed) throw new Error('Fixture needs a Hans theme mapping');
    collection.uZb('DejaVu Sans');
    var styles = deck.Le[0].Rs.ns.cma;
    if (!styles || !styles.Nia || !styles.Nia.kp[0])
        throw new Error('Fixture needs a body master style');
    var paragraph = styles.Nia.kp[0];
    paragraph.dc.b5 = 35000;
    paragraph.dc.Bj = 0;
    paragraph.nj.docsysKern = 1400;
    var note = deck.Le[0].Ry;
    var shape = note.Ojh() || note.rg.Kc[0];
    var content = shape.Yc.content;
    var run = content.aa[0].aa[0];
    if (typeof run.Uj !== 'function') throw new Error('Fixture needs a text run');
    run.Uj(' New speaker note');
    deck.Le[1].rg.Kc[0].Yc.content.aa[0].aa[0].Uj(' Edited');
    // A real slide deletion must carry notes with the remaining slide identities.
    deck.Le.splice(2, 1);
};
