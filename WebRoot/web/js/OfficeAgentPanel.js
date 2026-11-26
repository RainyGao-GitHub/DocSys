/* global base64_encode */
var OfficeAgentPanel = (function () {
    'use strict';
    var root = '/DocSystem/web/';
    var pluginRoot = window.location.origin + root + 'static/office-editor/sdkjs-plugins/docsys-ai/';
    var locatorKey = 'docsys.office.change';
    var documentType, target, wrapper, host, chat, status, partner, editor;
    var draftQueue = [];

    function normalized(document) {
        return { vid: Number(document.vid), path: String(document.path || '').split('/').filter(Boolean).map(function(part) {
            return part + '/';
        }).join(''), name: document.name };
    }

    function matches(document) {
        return target && document && JSON.stringify(normalized(document)) === JSON.stringify(target);
    }

    function editorPlugin() {
        editor = host && host.querySelector('iframe[name="frameEditor"]');
        if (!editor || new URL(editor.src, location.href).origin !== location.origin) return null;
        var frames = editor.contentDocument && editor.contentDocument.querySelectorAll('iframe');
        for (var frame of frames || []) {
            if (frame.src.startsWith(pluginRoot) && frame.contentWindow.docsysAI?.ready) return frame.contentWindow.docsysAI;
        }
        return null;
    }

    async function command(action, anchor) {
        var plugin = editorPlugin();
        if (!plugin) throw new Error('PLUGIN_NOT_READY');
        var timer;
        try {
            return await Promise.race([plugin.command({action: action, documentType: documentType, anchor: anchor}),
                new Promise(function(_, reject) { timer = setTimeout(function() { reject(new Error('COMMAND_TIMEOUT')); }, 6000); })]);
        } finally { clearTimeout(timer); }
    }

    function message(error) {
        switch (error.message) {
        case 'NO_SELECTION': return '请先在编辑器中选中文字、对象或单元格。';
        case 'UNSUPPORTED_SELECTION': return '暂不能加入这种选区。请缩小或改选一段文字、对象或区域。';
        case 'STALE_ANCHOR': case 'ANCHOR_EXPIRED': case 'ANCHOR_STALE': case 'LOCATION_STALE': return '原位置已变化，无法可靠跳转。';
        case 'PLUGIN_NOT_READY': return '编辑器尚未就绪，请稍候。';
        default: return '无法读取选区或定位。请确认正在编辑当前文件。';
        }
    }

    function showChat() {
        chat.hidden = false;
        document.getElementById('officeAgentToggle').setAttribute('aria-expanded', 'true');
        if (!chat.getAttribute('src')) chat.src = root + 'agent/index.html?' + new URLSearchParams({
            ctxKind: 'file', ctxVid: target.vid, ctxPath: target.path, ctxName: target.name, officePanel: '1'
        });
    }

    function connect(child) {
        if (!chat || child !== chat.contentWindow || typeof child.DocSysOfficeChat?.add !== 'function') return;
        partner = child;
        var queue = draftQueue;
        draftQueue = [];
        queue.forEach(function(selection) { partner.DocSysOfficeChat.add(selection); });
    }

    async function add() {
        try {
            var value = await command('selection');
            if (!value || !value.anchor || !value.label || typeof value.preview !== 'string') throw new Error('NO_SELECTION');
            draftQueue.push({document: target, label: value.label, preview: value.preview, anchor: value.anchor});
            showChat();
            if (partner) connect(partner);
            status.textContent = value.label + ' · 已加入任务';
        } catch (error) { status.textContent = message(error); }
    }

    async function locate(document, anchor) {
        if (!matches(document)) return false;
        try {
            var result = await command('locate', anchor);
            if (!result?.located) throw new Error('LOCATION_STALE');
            status.textContent = '已定位到改动';
        } catch (error) {
            status.textContent = message(error);
            throw new Error(status.textContent);
        }
        return true;
    }

    function install(info, type, config) {
        if (!Number.isSafeInteger(Number(info.vid)) || Number(info.vid) < 1 || info.shareId || info.commitId || info.isZip
                || !/\.(docx|pptx|xlsx)$/i.test(info.name)) return;
        var slot = document.getElementById('placeholder');
        if (!slot) return;
        documentType = type;
        target = normalized(info);
        config.editorConfig.plugins = { pluginsData: [pluginRoot + 'config.json'],
            autostart: ['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}'] };
        var stylesheet = document.createElement('link');
        stylesheet.rel = 'stylesheet';
        stylesheet.href = root + 'css/office-agent-panel.css';
        document.head.appendChild(stylesheet);
        wrapper = document.createElement('div');
        wrapper.className = 'office-agent-shell';
        wrapper.innerHTML = '<div class="office-agent-toolbar" aria-label="Office Agent">'
            + '<strong>DocSys Agent</strong><button type="button" id="officeAgentAdd">加入任务</button>'
            + '<span id="officeAgentStatus" role="status">选中文档中的文字、对象或单元格后加入任务</span>'
            + '<button type="button" id="officeAgentToggle" aria-controls="officeAgentChat" aria-expanded="false">任务面板</button>'
            + '</div><div class="office-agent-workspace"><div class="office-agent-document"></div>'
            + '<iframe id="officeAgentChat" title="DocSys Agent 任务面板" hidden></iframe></div>';
        slot.before(wrapper);
        host = wrapper.querySelector('.office-agent-document');
        host.appendChild(slot);
        chat = wrapper.querySelector('#officeAgentChat');
        status = wrapper.querySelector('#officeAgentStatus');
        var addButton = wrapper.querySelector('#officeAgentAdd');
        // Keep the live editor selection when the mouse moves to the toolbar.
        addButton.addEventListener('mousedown', function(event) { event.preventDefault(); });
        addButton.addEventListener('click', add);
        var toggle = wrapper.querySelector('#officeAgentToggle');
        toggle.addEventListener('click', function() {
            if (chat.hidden) showChat();
            else { chat.hidden = true; toggle.setAttribute('aria-expanded', 'false'); }
        });

        var pending = sessionStorage.getItem(locatorKey);
        sessionStorage.removeItem(locatorKey);
        if (pending) try {
            var selected = JSON.parse(pending);
            if (!matches(selected.document)) return;
            config.events.onDocumentReady = async function() {
                status.textContent = '正在定位改动…';
                var end = Date.now() + 10000;
                while (!editorPlugin() && Date.now() < end) await new Promise(function(resolve) { setTimeout(resolve, 100); });
                try { await locate(selected.document, selected.anchor); } catch (error) { status.textContent = error.message; }
            };
        } catch (_) { status.textContent = '改动位置无效。'; }
    }

    return { install: install, connect: connect, locate: locate, matches: matches };
})();
