window.p0 = { ready: false };
Asc.plugin.init = function () { window.p0.ready = true; };
window.addEventListener('message', function (event) {
    if (event.source !== window.parent || event.origin !== window.location.origin || event.data?.type !== 'docsys-p0-result') return;
    if (window.p0.pending?.id !== event.data.id) return;
    var pending = window.p0.pending;
    window.p0.pending = null;
    if (event.data.error) pending.reject(new Error(event.data.error));
    else pending.resolve(event.data.result);
});
window.p0.command = function (operation) {
    Asc.scope.operation = operation;
    Asc.scope.requestId = Date.now() + ':' + Math.random();
    Asc.plugin.info.interface = operation.action === 'read' || operation.action === 'select';
    return new Promise(function (resolve, reject) {
        window.p0.pending = { id: Asc.scope.requestId, resolve: resolve, reject: reject };
        Asc.plugin.callCommand(function () {
            var result = { type: 'docsys-p0-result', id: Asc.scope.requestId };
            try {
            var document = Api.GetDocument();
            var operation = Asc.scope.operation;
            if (operation.action === 'title') {
                var title = Api.CreateParagraph();
                title.AddText(operation.text);
                title.GetParaPr().SetJc('center');
                title.SetBold(true);
                title.SetFontSize(32);
                document.AddElement(0, title);
                title.Select();
            } else if (operation.action === 'select') {
                document.GetElement(operation.index).Select();
            } else if (operation.action === 'append') {
                document.GetElement(operation.index).AddText(operation.text);
            }
            var paragraphs = [];
            for (var i = 0; i < document.GetElementsCount(); i++) {
                var paragraph = document.GetElement(i);
                var selectedAll = paragraph.Ia.Un;
                paragraph.Ia.vd(true);
                try { paragraphs.push({ text: paragraph.Ia.tn(false, { Ze: false }), alignment: paragraph.GetParaPr().GetJc() }); }
                finally { paragraph.Ia.vd(selectedAll); }
            }
            result.result = paragraphs;
            } catch (error) { result.error = String(error.message || error); }
            var frames = window.document.querySelectorAll('iframe');
            for (var i = 0; i < frames.length; i++) {
                if (frames[i].src.includes('/sdkjs-plugins/docsys-p0/')) frames[i].contentWindow.postMessage(result, window.location.origin);
            }
        }, false, operation.action !== 'read', function () {
            if (window.p0.pending) {
                var pending = window.p0.pending;
                window.p0.pending = null;
                pending.reject(new Error('Command acknowledged without execution result'));
            }
        });
    });
};
