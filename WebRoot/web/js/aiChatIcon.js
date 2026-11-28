/**
 * AI floating button shared by project and Office pages.
 */
window.AI_CHAT_ZINDEX = 9998;	//高于业务弹窗（artDialog 自增序列/modal 1040/上传面板 999 等），低于右键菜单(9999)与 layer 提示(19891014)等系统级 UI

(function() {
	var ICON_ID = "ai-chat-icon";
	var STORE_KEY = "aiChatIconPos";
	var DRAG_SQUARE = 25;	//位移平方阈值（5px），小于它视为点击

	function init(icon) {
        icon.innerHTML = '<svg aria-hidden="true" viewBox="0 0 20 20"><text x="50%" y="60%" text-anchor="middle" font-weight="bold" font-size="12" fill="white">AI</text></svg>';

		icon.style.cursor = "grab";

		//把图标摆到视口内指定位置（fixed 定位，四边钳制防止拖丢）
		function applyPos(left, top) {
			var w = icon.offsetWidth || 60;
			var h = icon.offsetHeight || 60;
			left = Math.max(0, Math.min(left, window.innerWidth - w));
			top = Math.max(0, Math.min(top, window.innerHeight - h));
			icon.style.left = left + "px";
			icon.style.top = top + "px";
			icon.style.right = "auto";
			icon.style.bottom = "auto";	//初始定位是 bottom:30px，改用 top 前必须清掉
		}

		//恢复记忆位置（越界值会被 applyPos 钳回视口，窗口缩小后图标不会丢失）
		try {
			var pos = JSON.parse(localStorage.getItem(STORE_KEY) || "null");
			if(pos && isFinite(pos.left) && isFinite(pos.top)) {
				applyPos(pos.left, pos.top);
			}
		} catch(e) {}

		var pointer = null, dragging = false, lastUpWasDrag = false;
		var startX = 0, startY = 0, origX = 0, origY = 0, iconW = 60, iconH = 60;
		var dragMasks = [];

		//拖动期间给所有 iframe 盖透明遮罩（仿 zTree showIfameMask）：iframe 会捕获 mousemove/mouseup
		//导致图标拖进其区域后卡死、松手后从边缘瞬移；pointer-events:none 方案对 iframe 命中测试无效，必须物理遮挡
		function makeDragMasks() {
			var masks = [];
			var iframes = document.querySelectorAll("iframe");
			for(var i = 0; i < iframes.length; i++) {
				var r = iframes[i].getBoundingClientRect();
				if(r.width < 2 || r.height < 2) continue;	//隐藏的 iframe 无需遮盖
				var mask = document.createElement("div");
				//fixed + 视口坐标即可（拖动期间页面不滚动）；z-index 低于图标(9999)，高于 iframe 及页面内容
				mask.style.cssText = "position:fixed;left:" + r.left + "px;top:" + r.top
					+ "px;width:" + r.width + "px;height:" + r.height + "px;z-index:9997;background:transparent;";
				document.body.appendChild(mask);
				masks.push(mask);
			}
			return masks;
		}

		icon.addEventListener("pointerdown", function(e) {
			if(!e.isPrimary || e.button !== 0) return;
			pointer = e.pointerId;
			dragging = false;
			lastUpWasDrag = false;	//新一轮按下，清除上一次的抑制标记
			startX = e.clientX;
			startY = e.clientY;
			//参照 zTree 拖动（干净代理元素无任何过渡）：拖动跟随走 transform（只触发合成，不重排/不重绘渐变阴影），
			//并临时禁掉 hover/:active 的 transform 过渡——否则快速拖动时鼠标在图标边界移进移出，
			//scale/rotate 会以 0.3s 缓动反复震荡，视觉上表现为卡顿
			icon.style.transition = "none";
			icon.style.transform = "scale(1)";
			iconW = icon.offsetWidth || 60;
			iconH = icon.offsetHeight || 60;
			var rect = icon.getBoundingClientRect();
			origX = rect.left;
			origY = rect.top;
			e.preventDefault();	//避免拖动时选中页面文本
		});

		document.addEventListener("pointermove", function(e) {
			if(e.pointerId !== pointer) return;
			var dx = e.clientX - startX, dy = e.clientY - startY;
			if(!dragging) {
				if(dx*dx + dy*dy < DRAG_SQUARE) return;
				dragging = true;
				icon.style.cursor = "grabbing";
				document.body.style.userSelect = "none";
				dragMasks = makeDragMasks();
			}
			//视口内钳制；尺寸用 mousedown 时缓存的值，mousemove 内只写不读，避免每帧强制布局
			var nx = Math.max(0, Math.min(origX + dx, window.innerWidth - iconW));
			var ny = Math.max(0, Math.min(origY + dy, window.innerHeight - iconH));
			icon.style.transform = "translate(" + (nx - origX) + "px," + (ny - origY) + "px)";
		});

		function finishPointer(e) {
			if(e.pointerId === pointer) endDrag();
		}
		document.addEventListener("pointerup", finishPointer);
		document.addEventListener("pointercancel", finishPointer);

		//兜底：鼠标移出窗口（Alt+Tab 等）时 mouseup 丢失，同样要结束拖动并还原样式
		window.addEventListener("blur", function() {
			if(pointer !== null) endDrag();
		});

		function endDrag() {
			pointer = null;
			for(var i = 0; i < dragMasks.length; i++) { dragMasks[i].remove(); }
			dragMasks = [];
			if(dragging) {
				dragging = false;
				lastUpWasDrag = true;
				icon.style.cursor = "grab";
				document.body.style.userSelect = "";
				//落定：把 transform 位移折算进 left/top 后清掉 transform，恢复纯布局定位
				var rect = icon.getBoundingClientRect();
				icon.style.transform = "";
				applyPos(rect.left, rect.top);
				//transition 必须等 transform 清稳后再恢复（下一帧）：若在清 translate 前恢复，
				//"translate→无"会被浏览器当成一次 0.3s 过渡播放，图标表现为从拖动起点方向快速滑入落定点
				requestAnimationFrame(function() { icon.style.transition = ""; });
				try {
					localStorage.setItem(STORE_KEY, JSON.stringify({left: rect.left, top: rect.top}));
				} catch(e) {}
			} else {
				icon.style.transform = "";	//未拖动（纯点击）：恢复 hover/:active 的原生表现
				requestAnimationFrame(function() { icon.style.transition = ""; });
			}
		}

		//拖动结束后的那次 click 不应打开弹窗：capture 阶段拦截（早于 onclick 属性执行）
		icon.addEventListener("click", function(e) {
			if(lastUpWasDrag) {
				lastUpWasDrag = false;
				e.stopPropagation();
				e.preventDefault();
			}
		}, true);
	}

    function showWithModels(icon) {
        $.getJSON('/DocSystem/agent/models/list').done(function (reply) {
            $(icon).toggle(reply.success && (reply.data.systemModels.length > 0 || reply.data.userModels.length > 0));
        }).fail(function () { $(icon).hide(); });
    }

    // Agent opened without a document: docked on the right, the page content shrinks to make room.
    var PANEL_ID = "ai-page-panel";
    var PANEL_CSS = "#ai-page-panel{position:fixed;right:0;bottom:0;width:var(--ai-page-panel-width);z-index:" + (window.AI_CHAT_ZINDEX - 1)
        + ";display:flex;flex-direction:column;background:#fff;border-left:1px solid #ddd;box-shadow:-2px 0 8px rgba(0,0,0,.08)}"
        + "#ai-page-panel[hidden]{display:none}"
        + "#ai-page-panel>header{display:flex;align-items:center;justify-content:space-between;height:36px;padding:0 6px 0 12px;border-bottom:1px solid #eee;font-weight:bold}"
        + "#ai-page-panel>header button{border:0;background:none;font-size:20px;line-height:1;padding:4px 8px;cursor:pointer}"
        + "#ai-page-panel>iframe{flex:1;width:100%;border:0}"
        // The body becomes the containing block so absolutely positioned page columns shrink with it.
        + "body.ai-page-panel-open{--ai-page-panel-width:clamp(380px,40vw,640px);position:relative;min-height:100vh;margin-right:var(--ai-page-panel-width)}"
        + "@media (max-width:767px){body.ai-page-panel-open{--ai-page-panel-width:100vw;margin-right:0}}";

    function setExpanded(value) {
        var icon = document.getElementById(ICON_ID);
        if (icon) icon.setAttribute("aria-expanded", String(value));
    }

    function closePage() {
        var panel = document.getElementById(PANEL_ID);
        if (!panel || panel.hidden) return;
        var before = document.body.clientWidth;
        panel.hidden = true;
        document.body.classList.remove("ai-page-panel-open");
        setExpanded(false);
        $(window).trigger("aiPagePanel", [before]);
    }

    function togglePage(src) {
        var panel = document.getElementById(PANEL_ID);
        if (panel && !panel.hidden) { closePage(); return; }
        if (!panel) {
            var style = document.createElement("style");
            style.textContent = PANEL_CSS;
            document.head.appendChild(style);
            panel = document.createElement("aside");
            panel.id = PANEL_ID;
            panel.setAttribute("aria-label", "AI Agent");
            panel.innerHTML = '<header><span>AI Agent</span><button type="button" aria-label="Close">&times;</button></header><iframe title="AI Agent"></iframe>';
            panel.querySelector("iframe").src = src;
            panel.querySelector("button").onclick = closePage;
            document.body.appendChild(panel);
        }
        var nav = document.querySelector(".navbar-fixed-top");
        panel.style.top = (nav ? nav.offsetHeight : 0) + "px";
        var before = document.body.clientWidth;
        panel.hidden = false;
        document.body.classList.add("ai-page-panel-open");
        setExpanded(true);
        // Pages with their own column layout (project.html) rescale it to the narrower body.
        $(window).trigger("aiPagePanel", [before]);
    }

    var offices = new Map();
    window.AIChatIcon = {
        registerOffice: function (element, toggle) {
            if (!document.getElementById(ICON_ID)) return false;
            offices.set(element, toggle);
            closePage();
            return true;
        },
        togglePage: togglePage,
        toggleOffice: function () {
            var active, highest = -Infinity;
            for (var [element, toggle] of offices) {
                if (!element.isConnected) { offices.delete(element); continue; }
                if (!element.getBoundingClientRect().height) continue;
                var dialog = element.closest('.artDialog, .modal');
                var z = Number(dialog && getComputedStyle(dialog).zIndex) || 0;
                if (z >= highest) { highest = z; active = toggle; }
            }
            if (!active) return false;
            document.getElementById(ICON_ID).setAttribute('aria-expanded', String(active()));
            return true;
        },
        createOffice: function (toggle) {
            var icon = document.createElement('button');
            icon.id = ICON_ID;
            icon.type = 'button';
            icon.setAttribute('aria-label', 'AI');
            icon.setAttribute('aria-controls', 'officeAgentChat');
            icon.setAttribute('aria-expanded', 'false');
            icon.style.display = 'none';
            icon.onclick = function () { icon.setAttribute('aria-expanded', String(toggle())); };
            document.body.appendChild(icon);
            init(icon);
            showWithModels(icon);
        },
        showWithModels: showWithModels
    };
    document.addEventListener('DOMContentLoaded', function () {
        var icon = document.getElementById(ICON_ID);
        if (icon) init(icon);
    });
})();
