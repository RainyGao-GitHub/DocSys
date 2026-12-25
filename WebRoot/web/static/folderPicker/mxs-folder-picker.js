/* ==========================================================================
   MxsDoc 共享文件夹选择器（核心组件）
   - 不对应任何业务接口：数据由调用方注入 source.list(path, done)
   - 仅展示文件夹；顶部面包屑 / 返回 / 上一级 / 刷新 + 当前文件夹列表
   - 不依赖 jQuery / Bootstrap / artDialog / qiao / zTree
   ========================================================================== */
(function (window, document) {
  "use strict";

  var SVG_NS = "http://www.w3.org/2000/svg";
  var activePicker = null;
  var titleSeq = 0;

  var DEFAULT_LABELS = {
    computer: "此电脑",
    currentPath: "当前路径",
    back: "返回",
    up: "上一级",
    refresh: "刷新",
    close: "关闭",
    folders: "文件夹",
    loading: "正在加载...",
    currentFolder: "当前文件夹",
    unselected: "未选择磁盘或文件夹",
    selectPrompt: "请先进入一个磁盘或文件夹",
    empty: "此文件夹内没有子文件夹",
    loadFailed: "获取目录列表失败",
    retry: "重试",
    pathUnavailable: "原路径不存在或不可访问，已定位到根目录",
    truncated: "该目录下共 {total} 个子文件夹，仅显示前 500 个",
    confirm: "确定",
    cancel: "取消"
  };

  function hasOwn(obj, key) {
    return Object.prototype.hasOwnProperty.call(obj, key);
  }

  function resolveLabels(custom) {
    var result = {};
    var canTranslate = (typeof window._Lang === "function");
    for (var key in DEFAULT_LABELS) {
      if (!hasOwn(DEFAULT_LABELS, key)) {
        continue;
      }
      if (custom && custom[key] !== undefined && custom[key] !== null) {
        result[key] = String(custom[key]);
      } else if (canTranslate) {
        var translated = window._Lang(DEFAULT_LABELS[key]);
        result[key] = (typeof translated === "string" && translated !== "") ? translated : DEFAULT_LABELS[key];
      } else {
        result[key] = DEFAULT_LABELS[key];
      }
    }
    return result;
  }

  function make(tag, className, text) {
    var el = document.createElement(tag);
    if (className) {
      el.className = className;
    }
    if (text !== undefined && text !== null) {
      el.textContent = String(text);
    }
    return el;
  }

  function clearNode(node) {
    while (node.firstChild) {
      node.removeChild(node.firstChild);
    }
  }

  function createSvgPath(d, fill) {
    var path = document.createElementNS(SVG_NS, "path");
    path.setAttribute("d", d);
    if (fill) {
      path.setAttribute("fill", fill);
    }
    return path;
  }

  function createSvg(kind, className) {
    var svg = document.createElementNS(SVG_NS, "svg");
    svg.setAttribute("viewBox", "0 0 24 24");
    svg.setAttribute("aria-hidden", "true");
    svg.setAttribute("focusable", "false");
    if (className) {
      svg.setAttribute("class", className);
    }

    if (kind === "folder") {
      var back = createSvgPath("M3 6.5C3 5.12 4.12 4 5.5 4h4.1c.72 0 1.4.29 1.91.8l1.25 1.25c.19.19.44.29.71.29h3.03C18.43 6.34 19.5 7.41 19.5 8.75V9H3V6.5Z");
      back.setAttribute("class", "mxs-fp__folder-back");
      svg.appendChild(back);
      var front = createSvgPath("M3 8.25C3 7.56 3.56 7 4.25 7h15.5c.69 0 1.25.56 1.25 1.25v8.5C21 18.55 19.55 20 17.75 20h-11.5C4.45 20 3 18.55 3 16.75V8.25Z");
      front.setAttribute("class", "mxs-fp__folder-front");
      svg.appendChild(front);
      return svg;
    }

    var iconPaths = {
      back: ["M15 18l-6-6 6-6"],
      up: ["M12 19V5", "M5.5 11.5 12 5l6.5 6.5"],
      refresh: [
        "M20 11a8.1 8.1 0 0 0-15.5-2",
        "M4 4v5h5",
        "M4 13a8.1 8.1 0 0 0 15.5 2",
        "M20 20v-5h-5"
      ],
      chevron: ["M9 6l6 6-6 6"],
      close: ["M6 6l12 12", "M18 6L6 18"]
    };
    var paths = iconPaths[kind] || [];
    for (var i = 0; i < paths.length; i++) {
      svg.appendChild(createSvgPath(paths[i]));
    }
    return svg;
  }

  function normalizePage(raw, labels) {
    if (!raw || typeof raw !== "object" || typeof raw.path !== "string") {
      return null;
    }

    var folders = [];
    if (Array.isArray(raw.folders)) {
      for (var i = 0; i < raw.folders.length; i++) {
        var folder = raw.folders[i];
        if (!folder || typeof folder.name !== "string" || typeof folder.path !== "string" || folder.path === "") {
          continue;
        }
        folders.push({ name: folder.name, path: folder.path });
      }
    }

    var crumbs = [];
    if (Array.isArray(raw.crumbs)) {
      for (var j = 0; j < raw.crumbs.length; j++) {
        var crumb = raw.crumbs[j];
        if (!crumb || typeof crumb.name !== "string" || typeof crumb.path !== "string") {
          continue;
        }
        crumbs.push({ name: crumb.name, path: crumb.path });
      }
    }
    if (crumbs.length === 0) {
      crumbs.push({
        name: raw.path === "" ? labels.computer : raw.path,
        path: raw.path
      });
    }

    return {
      path: raw.path,
      parentPath: typeof raw.parentPath === "string" ? raw.parentPath : "",
      crumbs: crumbs,
      folders: folders,
      total: (typeof raw.total === "number" && isFinite(raw.total)) ? raw.total : null,
      truncated: raw.truncated === true
    };
  }

  function extractErrorMessage(err, fallback) {
    if (typeof err === "string" && err !== "") {
      return err;
    }
    if (err && typeof err.message === "string" && err.message !== "") {
      return err.message;
    }
    return fallback;
  }

  function MxsFolderPicker() {}

  MxsFolderPicker.open = function (options) {
    options = options || {};
    if (!options.source || typeof options.source.list !== "function") {
      if (window.console && console.error) {
        console.error("MxsFolderPicker.open() 缺少 source.list");
      }
      return null;
    }

    if (activePicker) {
      activePicker.close();
    }

    var labels = resolveLabels(options.labels);
    var opts = {
      title: options.title === undefined || options.title === null ? "" : String(options.title),
      initialPath: options.initialPath === undefined || options.initialPath === null ? "" : String(options.initialPath).trim(),
      source: options.source,
      onConfirm: typeof options.onConfirm === "function" ? options.onConfirm : null,
      onCancel: typeof options.onCancel === "function" ? options.onCancel : null
    };

    var state = {
      page: null,
      history: [],
      loading: false,
      error: null,
      notice: null,
      requestSeq: 0,
      lastFocused: document.activeElement || null
    };
    var ui = {};
    var root = null;
    var panel = null;
    var closed = false;
    var renderedPage = null;
    var titleId = "mxs-fp-title-" + (++titleSeq);

    function nextZIndex() {
      var max = 1050;
      var bodyChildren = document.body ? document.body.children : [];
      for (var i = 0; i < bodyChildren.length; i++) {
        var el = bodyChildren[i];
        if (el === root) {
          continue;
        }
        var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
        if (rect && rect.width === 0 && rect.height === 0) {
          continue;
        }
        var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
        if (!style || style.display === "none" || style.visibility === "hidden") {
          continue;
        }
        var z = parseInt(style.zIndex, 10);
        if (!isNaN(z) && z > max) {
          max = z;
        }
      }
      return max + 10;
    }

    function createIconButton(iconKind, ariaLabel, handler) {
      var btn = make("button", "mxs-fp__icon-btn");
      btn.type = "button";
      btn.setAttribute("aria-label", ariaLabel);
      btn.title = ariaLabel;
      btn.appendChild(createSvg(iconKind, "mxs-fp__icon"));
      btn.addEventListener("click", handler);
      return btn;
    }

    function buildDom() {
      root = make("div", "mxs-fp");
      panel = make("div", "mxs-fp__panel");
      panel.setAttribute("role", "dialog");
      panel.setAttribute("aria-modal", "true");
      panel.setAttribute("aria-labelledby", titleId);
      panel.tabIndex = -1;

      var header = make("div", "mxs-fp__header");
      var titleEl = make("h2", "mxs-fp__title", opts.title);
      titleEl.id = titleId;
      var closeBtn = createIconButton("close", labels.close, function () {
        destroy(true);
      });
      header.appendChild(titleEl);
      header.appendChild(closeBtn);

      var nav = make("div", "mxs-fp__nav");
      var backBtn = createIconButton("back", labels.back, goBack);
      var crumbs = document.createElement("nav");
      crumbs.className = "mxs-fp__crumbs";
      crumbs.setAttribute("aria-label", labels.currentPath);
      var navActions = make("div", "mxs-fp__nav-actions");
      var upBtn = createIconButton("up", labels.up, goUp);
      var refreshBtn = createIconButton("refresh", labels.refresh, refreshCurrent);
      navActions.appendChild(upBtn);
      navActions.appendChild(refreshBtn);
      nav.appendChild(backBtn);
      nav.appendChild(crumbs);
      nav.appendChild(navActions);

      var body = make("div", "mxs-fp__body");

      var footer = make("div", "mxs-fp__footer");
      var footerInfo = make("div", "mxs-fp__footer-info");
      var pathRow = make("div", "mxs-fp__path-row");
      pathRow.appendChild(make("span", "mxs-fp__path-label", labels.currentFolder));
      var pathValue = make("span", "mxs-fp__path-value", labels.unselected);
      pathRow.appendChild(pathValue);
      var hint = make("div", "mxs-fp__hint");
      hint.hidden = true;
      footerInfo.appendChild(pathRow);
      footerInfo.appendChild(hint);

      var actions = make("div", "mxs-fp__actions");
      var cancelBtn = make("button", "mxs-fp__btn", labels.cancel);
      cancelBtn.type = "button";
      cancelBtn.addEventListener("click", function () {
        destroy(true);
      });
      var confirmBtn = make("button", "mxs-fp__btn mxs-fp__btn--primary", labels.confirm);
      confirmBtn.type = "button";
      confirmBtn.addEventListener("click", confirmSelection);
      actions.appendChild(cancelBtn);
      actions.appendChild(confirmBtn);

      footer.appendChild(footerInfo);
      footer.appendChild(actions);

      panel.appendChild(header);
      panel.appendChild(nav);
      panel.appendChild(body);
      panel.appendChild(footer);
      root.appendChild(panel);

      root.addEventListener("click", function (ev) {
        if (ev.target === root) {
          if (ev.stopPropagation) {
            ev.stopPropagation();
          }
          destroy(true);
        }
      });

      ui = {
        root: root,
        panel: panel,
        backBtn: backBtn,
        crumbs: crumbs,
        upBtn: upBtn,
        refreshBtn: refreshBtn,
        body: body,
        pathValue: pathValue,
        hint: hint,
        cancelBtn: cancelBtn,
        confirmBtn: confirmBtn
      };
    }

    function renderCrumbs() {
      clearNode(ui.crumbs);
      if (!state.page) {
        return;
      }
      var crumbs = state.page.crumbs;
      for (var i = 0; i < crumbs.length; i++) {
        if (i > 0) {
          var sep = make("span", "mxs-fp__crumb-sep", "\u203a");
          sep.setAttribute("aria-hidden", "true");
          ui.crumbs.appendChild(sep);
        }
        var crumb = crumbs[i];
        var btn = make("button", "mxs-fp__crumb", crumb.name);
        btn.type = "button";
        btn.title = crumb.name;
        if (i === crumbs.length - 1) {
          btn.disabled = true;
          btn.classList.add("is-current");
          btn.setAttribute("aria-current", "page");
        } else {
          (function (crumbPath) {
            btn.addEventListener("click", function () {
              navigateTo(crumbPath);
            });
          })(crumb.path);
        }
        ui.crumbs.appendChild(btn);
      }
      ui.crumbs.scrollLeft = ui.crumbs.scrollWidth;
    }

    function formatTruncated(total) {
      return String(labels.truncated).replace("{total}", total === null || total === undefined ? "" : String(total));
    }

    function createBanner(type, message, withRetry) {
      var banner = make("div", "mxs-fp__banner mxs-fp__banner--" + type);
      banner.setAttribute("role", type === "error" ? "alert" : "status");
      banner.appendChild(make("span", "mxs-fp__banner-text", message));
      if (withRetry) {
        var retryBtn = make("button", "mxs-fp__retry", labels.retry);
        retryBtn.type = "button";
        retryBtn.addEventListener("click", retryError);
        banner.appendChild(retryBtn);
      }
      return banner;
    }

    function renderBody(oldList, oldScroll, oldPage) {
      clearNode(ui.body);
      var page = state.page;

      if (!page) {
        if (state.notice) {
          ui.body.appendChild(createBanner("notice", state.notice, false));
        }
        if (state.loading) {
          var loading = make("div", "mxs-fp__empty");
          loading.appendChild(make("div", "mxs-fp__spinner"));
          loading.appendChild(make("span", null, labels.loading));
          ui.body.appendChild(loading);
        } else if (state.error) {
          var stateWrap = make("div", "mxs-fp__state");
          var stateBox = make("div", "mxs-fp__state-box");
          stateBox.appendChild(createBanner("error", state.error.message, true));
          stateWrap.appendChild(stateBox);
          ui.body.appendChild(stateWrap);
        }
        return;
      }

      var head = make("div", "mxs-fp__list-head");
      head.appendChild(make("span", null, labels.folders));
      if (state.loading) {
        head.appendChild(make("span", "mxs-fp__loading-label", labels.loading));
      }
      ui.body.appendChild(head);

      if (state.notice) {
        ui.body.appendChild(createBanner("notice", state.notice, false));
      }
      if (state.error) {
        ui.body.appendChild(createBanner("error", state.error.message, true));
      }
      if (page.truncated) {
        ui.body.appendChild(createBanner("notice", formatTruncated(page.total), false));
      }

      if (page.folders.length === 0) {
        ui.body.appendChild(make("div", "mxs-fp__empty", labels.empty));
        return;
      }

      var list = document.createElement("ul");
      list.className = "mxs-fp__list";
      if (state.loading) {
        list.classList.add("is-loading");
      }
      list.setAttribute("aria-busy", state.loading ? "true" : "false");

      for (var i = 0; i < page.folders.length; i++) {
        (function (folder) {
          var li = make("li", "mxs-fp__item");
          var row = make("button", "mxs-fp__row");
          row.type = "button";
          row.title = folder.name;

          var iconWrap = make("span", "mxs-fp__folder-icon");
          iconWrap.setAttribute("aria-hidden", "true");
          iconWrap.appendChild(createSvg("folder", "mxs-fp__folder-svg"));

          var nameEl = make("span", "mxs-fp__folder-name", folder.name);

          var chevron = make("span", "mxs-fp__chevron");
          chevron.setAttribute("aria-hidden", "true");
          chevron.appendChild(createSvg("chevron", "mxs-fp__icon"));

          row.appendChild(iconWrap);
          row.appendChild(nameEl);
          row.appendChild(chevron);
          row.addEventListener("click", function () {
            navigateTo(folder.path);
          });

          li.appendChild(row);
          list.appendChild(li);
        })(page.folders[i]);
      }

      ui.body.appendChild(list);
      if (state.page === oldPage && oldList) {
        list.scrollTop = oldScroll;
      }
    }

    function updateControls() {
      ui.backBtn.disabled = state.history.length === 0;
      ui.upBtn.disabled = !state.page || !state.page.parentPath;
      ui.refreshBtn.disabled = !state.page || state.loading;
      ui.confirmBtn.disabled = state.loading || !state.page || state.page.path === "";
    }

    function updateFooter() {
      var page = state.page;
      if (page && page.path) {
        ui.pathValue.textContent = page.path;
        ui.pathValue.title = page.path;
      } else {
        ui.pathValue.textContent = labels.unselected;
        ui.pathValue.title = "";
      }
      var isVirtualRoot = !!(page && page.path === "");
      ui.hint.textContent = isVirtualRoot ? labels.selectPrompt : "";
      ui.hint.hidden = !isVirtualRoot;
    }

    function render() {
      if (closed) {
        return;
      }
      var activeEl = document.activeElement;
      var focusWasInside = !!(activeEl && root.contains(activeEl));
      var oldList = ui.body.querySelector(".mxs-fp__list");
      var oldScroll = oldList ? oldList.scrollTop : 0;
      var oldPage = renderedPage;

      renderCrumbs();
      renderBody(oldList, oldScroll, oldPage);
      updateControls();
      updateFooter();
      root.classList.toggle("mxs-fp--loading", state.loading);
      renderedPage = state.page;

      if (focusWasInside && !root.contains(document.activeElement)) {
        try {
          ui.panel.focus({ preventScroll: true });
        } catch (e) {
          ui.panel.focus();
        }
      }
    }

    function requestPath(path, context) {
      context = context || {};
      var seq = ++state.requestSeq;
      var settled = false;
      state.loading = true;
      state.error = null;
      if (context.notice !== undefined) {
        state.notice = context.notice;
      } else if (!context.keepNotice) {
        state.notice = null;
      }
      render();

      function finished(err, page) {
        if (settled) {
          return;
        }
        settled = true;
        if (closed || seq !== state.requestSeq) {
          return;
        }
        state.loading = false;

        if (err) {
          if (context.mode === "initial") {
            requestPath("", { mode: "fallbackRoot", notice: labels.pathUnavailable });
            return;
          }
          state.error = {
            message: extractErrorMessage(err, labels.loadFailed),
            path: path,
            context: context
          };
          render();
          return;
        }

        var normalized = normalizePage(page, labels);
        if (!normalized) {
          state.error = {
            message: labels.loadFailed,
            path: path,
            context: context
          };
          render();
          return;
        }

        if (context.mode === "back") {
          if (state.history.length > 0) {
            state.history.pop();
          }
        } else if (context.mode === "navigate" && context.pushFromPath !== null && context.pushFromPath !== undefined) {
          state.history.push(context.pushFromPath);
        }

        if (normalized.path === "" && normalized.folders.length === 1 && context.autoEnterSingleRoot !== false) {
          requestPath(normalized.folders[0].path, {
            mode: "autoRoot",
            autoEnterSingleRoot: false,
            keepNotice: true
          });
          return;
        }

        state.page = normalized;
        render();
      }

      try {
        opts.source.list(path, finished);
      } catch (e) {
        finished(e || { message: labels.loadFailed }, null);
      }
    }

    function navigateTo(path) {
      if (closed || typeof path !== "string") {
        return;
      }
      var fromPath = state.page ? state.page.path : null;
      requestPath(path, {
        mode: "navigate",
        pushFromPath: fromPath
      });
    }

    function goBack() {
      if (closed || state.history.length === 0) {
        return;
      }
      var target = state.history[state.history.length - 1];
      requestPath(target, { mode: "back" });
    }

    function goUp() {
      if (closed || !state.page || !state.page.parentPath) {
        return;
      }
      navigateTo(state.page.parentPath);
    }

    function refreshCurrent() {
      if (closed || !state.page || state.loading) {
        return;
      }
      requestPath(state.page.path, { mode: "refresh" });
    }

    function retryError() {
      if (closed || !state.error) {
        return;
      }
      var failed = state.error;
      requestPath(failed.path, failed.context);
    }

    function getFocusable() {
      var nodes = root.querySelectorAll("button:not(:disabled)");
      var result = [];
      for (var i = 0; i < nodes.length; i++) {
        if (nodes[i].offsetParent !== null) {
          result.push(nodes[i]);
        }
      }
      return result;
    }

    function handleKeyDown(ev) {
      if (closed) {
        return;
      }
      var key = ev.key;
      if (key === "Escape" || key === "Esc" || ev.keyCode === 27) {
        if (ev.preventDefault) {
          ev.preventDefault();
        }
        ev.stopPropagation();
        if (ev.stopImmediatePropagation) {
          ev.stopImmediatePropagation();
        }
        destroy(true);
        return;
      }
      if (key === "Tab" || ev.keyCode === 9) {
        var focusables = getFocusable();
        if (focusables.length === 0) {
          if (ev.preventDefault) {
            ev.preventDefault();
          }
          ui.panel.focus();
          return;
        }
        var active = document.activeElement;
        var idx = -1;
        for (var i = 0; i < focusables.length; i++) {
          if (focusables[i] === active) {
            idx = i;
            break;
          }
        }
        if (idx === -1) {
          if (ev.preventDefault) {
            ev.preventDefault();
          }
          (ev.shiftKey ? focusables[focusables.length - 1] : focusables[0]).focus();
        } else if (ev.shiftKey && idx === 0) {
          if (ev.preventDefault) {
            ev.preventDefault();
          }
          focusables[focusables.length - 1].focus();
        } else if (!ev.shiftKey && idx === focusables.length - 1) {
          if (ev.preventDefault) {
            ev.preventDefault();
          }
          focusables[0].focus();
        }
      }
    }

    function handleResize() {
      if (closed || !ui.crumbs) {
        return;
      }
      ui.crumbs.scrollLeft = ui.crumbs.scrollWidth;
    }

    function destroy(notifyCancel) {
      if (closed) {
        return;
      }
      closed = true;
      state.requestSeq++;
      document.removeEventListener("keydown", handleKeyDown, true);
      window.removeEventListener("resize", handleResize);
      if (root && root.parentNode) {
        root.parentNode.removeChild(root);
      }
      if (activePicker === handle) {
        activePicker = null;
      }
      var lastFocused = state.lastFocused;
      if (lastFocused && lastFocused !== document.body && document.documentElement.contains(lastFocused) && typeof lastFocused.focus === "function") {
        try {
          lastFocused.focus();
        } catch (e) {
          /* ignore focus restore failure */
        }
      }
      if (notifyCancel && opts.onCancel) {
        opts.onCancel();
      }
    }

    function confirmSelection() {
      if (closed || state.loading || !state.page || state.page.path === "") {
        return;
      }
      var selectedPath = state.page.path;
      var callback = opts.onConfirm;
      destroy(false);
      if (callback) {
        callback(selectedPath);
      }
    }

    var handle = {
      close: function () {
        destroy(true);
      }
    };
    activePicker = handle;

    buildDom();
    root.style.zIndex = String(nextZIndex());
    document.body.appendChild(root);
    document.addEventListener("keydown", handleKeyDown, true);
    window.addEventListener("resize", handleResize);
    try {
      panel.focus({ preventScroll: true });
    } catch (e) {
      panel.focus();
    }

    if (opts.initialPath !== "") {
      requestPath(opts.initialPath, { mode: "initial" });
    } else {
      requestPath("", { mode: "root" });
    }

    return handle;
  };

  window.MxsFolderPicker = MxsFolderPicker;
})(window, document);
