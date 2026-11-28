var OfficeAgentPanel = (function () {
    'use strict';
    var root = '/DocSystem/web/';
    var pluginRoot = window.location.origin + root + 'static/office-editor/sdkjs-plugins/docsys-ai/';
    var resolvePlugin;
    var locatorKey = 'docsys.office.change';
    var documentType, target, host, chat, partner, ready, current, removed, readOnly, mobileDialog;
    var status = '';

    function normalized(document) {
        return { vid: Number(document.vid), path: String(document.path || '').split('/').filter(Boolean).map(function(part) {
            return part + '/';
        }).join(''), name: document.name };
    }

    function matches(document) {
        return target && document && JSON.stringify(normalized(document)) === JSON.stringify(target);
    }

    async function withPlugin(action) {
        var timer;
        try {
            return await Promise.race([ready.then(action), new Promise(function (_, reject) {
                timer = setTimeout(function () { reject(new Error('PLUGIN_NOT_READY')); }, 6000);
            })]);
        } finally { clearTimeout(timer); }
    }

    function message(error) {
        switch (error.message) {
        case 'UNSUPPORTED_SELECTION': return '暂不支持这种选区，请改选内容或取消选中。';
        case 'STALE_ANCHOR': case 'ANCHOR_EXPIRED': case 'ANCHOR_STALE': case 'LOCATION_STALE': return '原位置已变化，无法可靠跳转。';
        case 'PLUGIN_NOT_READY': return '编辑器尚未就绪，请稍候。';
        default: return '无法读取选区或定位。请确认正在打开当前文件。';
        }
    }

    function showStatus(text) {
        status = text;
        if (partner) partner.status(text);
    }

    function toggle() {
        if (mobileDialog) {
            if (mobileDialog.open) mobileDialog.close();
            else {
                loadChat();
                mobileDialog.showModal();
            }
            return mobileDialog.open;
        }
        chat.hidden = !chat.hidden;
        if (!chat.hidden) loadChat();
        return !chat.hidden;
    }

    function loadChat() {
        if (!chat.hasAttribute('src')) chat.src = root + 'agent/index.html?' + new URLSearchParams({
            ctxKind: 'file', ctxVid: target.vid, ctxPath: target.path, ctxName: target.name, officePanel: '1'
        });
    }

    function connect(child, panel) {
        if (child !== chat.contentWindow) return;
        partner = panel;
        partner.status(status);
        partner.readOnly(readOnly);
        partner.selection(removed ? null : current);
    }

    function update(value) {
        var selection = value ? {document: target, label: value.label, preview: value.preview, anchor: value.anchor} : null;
        if (JSON.stringify(selection) === JSON.stringify(current)) return;
        removed = false;
        current = selection;
        if (partner) partner.selection(selection);
    }

    function removeSelection() {
        removed = true;
        partner.selection(null);
    }

    async function snapshot() {
        if (mobileDialog) return [];
        try {
            var value = await withPlugin(function (plugin) { return plugin.selection(documentType); });
            update(value);
            showStatus('');
            return !removed && current ? [current] : [];
        } catch (error) {
            showStatus(message(error));
            throw new Error(status);
        }
    }

    async function locate(document, anchor) {
        if (!matches(document)) return false;
        try {
            var result = await withPlugin(function (plugin) {
                return plugin.locate(documentType, anchor);
            });
            if (!result?.located) throw new Error('LOCATION_STALE');
            showStatus('已定位到改动');
        } catch (error) {
            showStatus(message(error));
            throw new Error(status);
        }
        return true;
    }

    function pluginReady(frame) {
        // The plugin loads inside the editor iframe, which is inside this document area.
        if (frame.ownerDocument.defaultView.frameElement.parentElement !== host) return;
        var plugin = frame.contentWindow.docsysAI;
        plugin.watchSelection(documentType, function (error, value) {
            if (error) update(null);
            else update(value);
            if (error || status !== '已定位到改动') showStatus(error ? message(error) : '');
        });
        resolvePlugin(plugin);
    }

    function install(info, type, config) {
        if (!Number.isSafeInteger(Number(info.vid)) || Number(info.vid) < 1 || info.shareId || info.commitId || info.isZip
                || !/\.(docx?|pptx?|xlsx?)$/i.test(info.name)) return;
        var slot = document.getElementById('placeholder');
        documentType = type;
        target = normalized(info);
        readOnly = config.editorConfig.mode === 'view' || /\.(doc|ppt|xls)$/i.test(info.name);
        var wrapper = document.createElement('div');
        wrapper.className = 'office-agent-shell';
        wrapper.innerHTML = '<div class="office-agent-document"></div>';
        slot.before(wrapper);
        host = wrapper.querySelector('.office-agent-document');
        host.appendChild(slot);
        current = null;
        removed = false;
        partner = null;
        var outer = window.frameElement || wrapper;
        var registered = outer.ownerDocument.defaultView.AIChatIcon?.registerOffice(outer, toggle);
        var ownerDocument = registered ? outer.ownerDocument : document;
        var mobile = config.type === 'mobile';
        chat = (mobile ? ownerDocument : document).createElement('iframe');
        chat.id = 'officeAgentChat';
        chat.title = 'DocSys Agent 任务面板';
        chat.officeAgent = { panel: OfficeAgentPanel, mobile: mobile };
        mobileDialog = null;
        if (mobile) {
            // Use the viewport of the dialog host, not the smaller ArtDialog iframe.
            mobileDialog = ownerDocument.createElement('dialog');
            mobileDialog.className = 'office-agent-mobile';
            mobileDialog.setAttribute('aria-label', chat.title);
            mobileDialog.innerHTML = '<div class="office-agent-mobile-header"><button type="button">关闭面板</button></div>';
            mobileDialog.appendChild(chat);
            (registered && window.frameElement ? outer.parentElement : wrapper).appendChild(mobileDialog);
            mobileDialog.querySelector('button').onclick = function () { mobileDialog.close(); };
            mobileDialog.addEventListener('close', function () {
                ownerDocument.getElementById('ai-chat-icon').setAttribute('aria-expanded', 'false');
            });
            showStatus('');
        } else {
            chat.hidden = true;
            wrapper.appendChild(chat);
            showStatus('编辑器正在加载…');
            ready = new Promise(function (resolve) { resolvePlugin = resolve; });
            config.editorConfig.plugins = { pluginsData: [pluginRoot + 'config.json'],
                autostart: ['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}'] };
        }
        if (!registered) window.AIChatIcon.createOffice(toggle);

        var pending = sessionStorage.getItem(locatorKey);
        sessionStorage.removeItem(locatorKey);
        if (!mobile && pending) {
            var selected = JSON.parse(pending);
            if (matches(selected.document)) {
                config.events.onDocumentReady = function () {
                    locate(selected.document, selected.anchor).catch(function (error) {
                        showStatus(error.message);
                        if (chat.hidden) toggle();
                    });
                };
            }
        }
    }

    return { install: install, connect: connect, locate: locate, matches: matches, pluginReady: pluginReady,
        removeSelection: removeSelection, snapshot: snapshot };
})();
