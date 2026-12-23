/* ==========================================================================
   MxsDoc 文件夹选择器数据源适配（前台仓库目录）
   - 仅调用现有 /DocSystem/Repos/getServerDirList.do
   - 把接口响应映射为 MxsFolderPicker 的通用分页模型
   ========================================================================== */
(function (window) {
  "use strict";

  var API_URL = "/DocSystem/Repos/getServerDirList.do";
  var REQUEST_TIMEOUT_MS = 30000;

  function translate(text) {
    if (typeof window._Lang === "function") {
      var translated = window._Lang(text);
      if (typeof translated === "string" && translated !== "") {
        return translated;
      }
    }
    return text;
  }

  function getLocale() {
    if (window.langType === "en" || window.langExt === "_en") {
      return "en";
    }
    return "zh";
  }

  function samePathCaseInsensitive(a, b) {
    return String(a).toLowerCase() === String(b).toLowerCase();
  }

  function displayRootName(path) {
    if (path === "/") {
      return "/";
    }
    if (/^[A-Za-z]:\/?$/.test(path)) {
      return path.charAt(0).toUpperCase() + ":";
    }
    return path;
  }

  function normalizeFolders(rawList) {
    var folders = [];
    if (!Array.isArray(rawList)) {
      return folders;
    }
    for (var i = 0; i < rawList.length; i++) {
      var item = rawList[i];
      if (!item || typeof item.name !== "string" || typeof item.path !== "string" || item.path === "") {
        continue;
      }
      folders.push({ name: item.name, path: item.path });
    }
    var locale = getLocale();
    folders.sort(function (a, b) {
      return String(a.name).localeCompare(String(b.name), locale);
    });
    return folders;
  }

  function normalizeRoots(rawRoots) {
    var roots = [];
    if (!Array.isArray(rawRoots)) {
      return roots;
    }
    for (var i = 0; i < rawRoots.length; i++) {
      var raw = rawRoots[i];
      var path = "";
      if (typeof raw === "string") {
        path = raw;
      } else if (raw && typeof raw.path === "string") {
        path = raw.path;
      }
      if (path === "") {
        continue;
      }
      roots.push({ name: displayRootName(path), path: path });
    }
    var locale = getLocale();
    roots.sort(function (a, b) {
      return String(a.name).localeCompare(String(b.name), locale);
    });
    return roots;
  }

  function findRoot(roots, path) {
    for (var i = 0; i < roots.length; i++) {
      if (path.toLowerCase().indexOf(roots[i].path.toLowerCase()) === 0) {
        return roots[i];
      }
    }
    return null;
  }

  function buildCrumbsFromPath(roots, path) {
    var crumbs = [];
    var root = findRoot(roots, path);
    if (!root) {
      crumbs.push({ name: path, path: path });
      return crumbs;
    }
    crumbs.push({ name: displayRootName(root.path), path: root.path });
    if (root.path === path) {
      return crumbs;
    }
    var rest = path.substring(root.path.length);
    var segments = rest.split("/");
    var acc = root.path;
    for (var i = 0; i < segments.length; i++) {
      var seg = segments[i];
      if (seg === "") {
        continue;
      }
      acc += seg + "/";
      crumbs.push({ name: seg, path: acc });
    }
    return crumbs;
  }

  function buildCrumbs(data, roots, path) {
    var computerName = translate("此电脑");
    var multipleRoots = roots.length > 1;

    if (path === "") {
      return [{ name: computerName, path: "" }];
    }

    var crumbs = [];
    var chain = data.chain;
    var hasChain = false;
    if (Array.isArray(chain) && chain.length > 0) {
      for (var i = 0; i < chain.length; i++) {
        var item = chain[i];
        if (!item || typeof item.path !== "string" || item.path === "") {
          continue;
        }
        var isRoot = false;
        for (var j = 0; j < roots.length; j++) {
          if (samePathCaseInsensitive(roots[j].path, item.path)) {
            isRoot = true;
            break;
          }
        }
        var name = isRoot
          ? displayRootName(item.path)
          : (typeof item.name === "string" && item.name !== "" ? item.name : item.path);
        crumbs.push({ name: name, path: item.path });
        hasChain = true;
      }
    }

    if (!hasChain) {
      crumbs = buildCrumbsFromPath(roots, path);
    }

    if (multipleRoots) {
      crumbs.unshift({ name: computerName, path: "" });
    }
    return crumbs;
  }

  function mapResponse(data) {
    data = data || {};
    var roots = normalizeRoots(data.roots);
    var path = (typeof data.currentPath === "string") ? data.currentPath : "";
    var parentPath = (typeof data.parentPath === "string") ? data.parentPath : "";

    var folders;
    if (path === "") {
      folders = normalizeFolders(roots);
    } else {
      folders = normalizeFolders(data.dirList);
    }

    return {
      path: path,
      parentPath: parentPath,
      crumbs: buildCrumbs(data, roots, path),
      folders: folders,
      total: (typeof data.total === "number") ? data.total : null,
      truncated: data.truncated === true
    };
  }

  function requestList(path, done) {
    var finished = false;
    function finish(err, page) {
      if (finished) {
        return;
      }
      finished = true;
      if (err) {
        done(err, null);
      } else {
        done(null, page);
      }
    }

    var xhr;
    try {
      xhr = new XMLHttpRequest();
      xhr.open("POST", API_URL, true);
      xhr.setRequestHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
      xhr.setRequestHeader("X-Requested-With", "XMLHttpRequest");
      xhr.timeout = REQUEST_TIMEOUT_MS;
    } catch (e) {
      finish({ message: translate("获取目录列表失败") }, null);
      return;
    }

    xhr.onreadystatechange = function () {
      if (xhr.readyState !== 4) {
        return;
      }
      if (xhr.status < 200 || xhr.status >= 300) {
        finish({ message: translate("服务器异常") + (xhr.status ? " (" + xhr.status + ")" : "") }, null);
        return;
      }

      var ret;
      try {
        ret = JSON.parse(xhr.responseText);
      } catch (e) {
        finish({ message: translate("服务器返回异常") }, null);
        return;
      }

      if (!ret || ret.status !== "ok") {
        var message = ret && (ret.msgInfo || ret.msg)
          ? String(ret.msgInfo || ret.msg)
          : translate("获取目录列表失败");
        finish({ message: message }, null);
        return;
      }

      try {
        finish(null, mapResponse(ret.data));
      } catch (e) {
        finish({ message: translate("服务器返回异常") }, null);
      }
    };
    xhr.onerror = function () {
      finish({ message: translate("服务器异常") }, null);
    };
    xhr.ontimeout = function () {
      finish({ message: translate("请求超时，请重试") }, null);
    };
    xhr.onabort = function () {
      finish({ message: translate("获取目录列表失败") }, null);
    };

    try {
      xhr.send("path=" + encodeURIComponent(path === null || path === undefined ? "" : String(path)));
    } catch (e) {
      finish({ message: translate("获取目录列表失败") }, null);
    }
  }

  window.MxsFolderSources = window.MxsFolderSources || {};
  window.MxsFolderSources.repos = function () {
    return {
      list: function (path, done) {
        requestList(path, done);
      }
    };
  };
})(window);
