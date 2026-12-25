var OfficeAgentPanel = (function () {
    'use strict';
    var root = '/DocSystem/web/';
    var pluginRoot = window.location.origin + root + 'static/sdkjs-plugins/docsys-ai/';
    var resolvePlugin;
    var locatorKey = 'docsys.office.change';
    var documentType, target, host, chat, chatPanel, icon, partner, ready, current, removed, readOnly, mobileDialog;
    var status = '';

    function normalized(document) {
        return { vid: Number(document.vid), path: String(document.path || '').split('/').filter(Boolean).map(function(part) {
            return part + '/';
        }).join(''), name: document.name, authCode: document.authCode || '',
            //个人版链路特征（userId=-2=LocalFileUser）：AI面板据此进入「我的电脑」视角
            myComputer: Number(document.userId) === -2 ? '1' : '' };
    }

    function matches(document) {
        //TODO: 只比对身份键（vid/path/name）——authCode/myComputer是面板内部权限数据，
        //选区契约文档只带三键（update()即按此剥离），全量比对会让个人版每次定位都失配
        //而落入popup跳转（脱离LocalFileUser页面，即"定位到改动后变成非个人版形态"的根因）
        if (!target || !document) return false;
        var a = normalized(document);
        return a.vid === target.vid && a.path === target.path && a.name === target.name;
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

    function setIconVisible(visible) {
        // 任务面板打开期间隐藏悬浮球、关闭后恢复；用 visibility 避免与 showWithAgentEnabled 的 display 控制互相覆盖
        if (icon) icon.style.visibility = visible ? '' : 'hidden';
    }

    function toggle() {
        if (mobileDialog) {
            if (mobileDialog.open) mobileDialog.close();
            else {
                loadChat();
                mobileDialog.showModal();
            }
            setIconVisible(!mobileDialog.open);
            return mobileDialog.open;
        }
        chatPanel.hidden = !chatPanel.hidden;
        if (!chatPanel.hidden) loadChat();
        setIconVisible(chatPanel.hidden);
        return !chatPanel.hidden;
    }

    function loadChat() {
        if (!chat.hasAttribute('src')) {
            //个人版本地文件编辑（免登录）：带authCode让AI面板以localFileUser身份访问agent接口
            var chatParams = { ctxKind: 'file', ctxVid: target.vid, ctxPath: target.path, ctxName: target.name, officePanel: '1' };
            if (target.authCode) chatParams.authCode = target.authCode;
            if (target.myComputer) chatParams.myComputer = '1';	//个人版视角：AI面板@选择器显示「我的电脑」
            chatParams._t = Date.now();	//缓存破坏：保证agent页面更新后iframe总是拉最新版
            chat.src = root + 'agent/index.html?' + new URLSearchParams(chatParams);
        }
    }

    function connect(child, panel) {
        if (child !== chat.contentWindow) return;
        partner = panel;
        partner.status(status);
        partner.readOnly(readOnly);
        partner.selection(removed ? null : current);
    }

    function update(value) {
        // 选区契约只允许 document 带 vid/path/name 三键（OfficeTaskScope.parse 严格校验）；
        // target 里的 authCode/myComputer 是个人版面板权限链路的内部数据，不能进入选区
        var selection = value ? {document: {vid: target.vid, path: target.path, name: target.name}, label: value.label, preview: value.preview, anchor: value.anchor} : null;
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
        var mobile = config.type === 'mobile';
        chat = document.createElement('iframe');
        chat.id = 'officeAgentChat';
        chat.title = 'DocSys Agent 任务面板';
        chat.officeAgent = { panel: OfficeAgentPanel, mobile: mobile };
        mobileDialog = null;
        if (mobile) {
            mobileDialog = document.createElement('dialog');
            mobileDialog.className = 'office-agent-mobile';
            mobileDialog.setAttribute('aria-label', chat.title);
            mobileDialog.innerHTML = '<div class="office-agent-mobile-header"><button type="button">关闭面板</button></div>';
            mobileDialog.appendChild(chat);
            wrapper.appendChild(mobileDialog);
            mobileDialog.querySelector('button').onclick = function () { mobileDialog.close(); };
            mobileDialog.addEventListener('close', function () {
                document.getElementById('ai-chat-icon').setAttribute('aria-expanded', 'false');
                setIconVisible(true);
            });
            showStatus('');
        } else {
            chatPanel = document.createElement('div');
            chatPanel.className = 'office-agent-chat';
            chatPanel.hidden = true;
            var bar = document.createElement('div');
            bar.className = 'office-agent-chat-bar';
            // 导航栏背景随文档类型着色（Word蓝/PPT红/Excel绿），与编辑器工具栏视觉一致
            bar.setAttribute('data-doctype', documentType);
            bar.innerHTML = '<button type="button" aria-label="关闭任务面板">×</button>';
            bar.querySelector('button').onclick = toggle;
            chatPanel.appendChild(bar);
            chatPanel.appendChild(chat);
            wrapper.appendChild(chatPanel);
            showStatus('编辑器正在加载…');
            ready = new Promise(function (resolve) { resolvePlugin = resolve; });
            config.editorConfig.plugins = { pluginsData: [pluginRoot + 'config.json'],
                autostart: ['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}'] };
        }
        // 编辑器页面拥有自己的悬浮球（内嵌弹窗场景下球位于编辑器页面内部），与宿主页面的 AI 图标互不关联；
        // 球外观按文档类型区分（Word蓝/PPT红/Excel绿），默认停靠右下角
        window.AIChatIcon?.createOffice(toggle);
        icon = document.getElementById('ai-chat-icon');
        if (icon) icon.setAttribute('data-doctype', documentType);

        var pending = sessionStorage.getItem(locatorKey);
        sessionStorage.removeItem(locatorKey);
        if (!mobile && pending) {
            var selected = JSON.parse(pending);
            if (matches(selected.document)) {
                config.events.onDocumentReady = function () {
                    locate(selected.document, selected.anchor).catch(function (error) {
                        showStatus(error.message);
                        if (chatPanel.hidden) toggle();
                    });
                };
            }
        }
    }

    return { install: install, connect: connect, locate: locate, matches: matches, pluginReady: pluginReady,
        removeSelection: removeSelection, snapshot: snapshot };
})();
