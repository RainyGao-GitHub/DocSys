package com.DocSystem.common;

import java.io.IOException;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * DocSys's own pages, scripts and styles are referenced without version suffixes, so heuristic
 * browser caching kept serving pre-deployment copies. Ask browsers to revalidate them; an
 * unchanged file still costs only a 304. Third-party bundles under /web/static/ keep their caching,
 * except the Office files DocSys ships or patches: the docsys-ai plugin, the patched sdkjs bundles
 * and the plugin catalog. A stale plugin never reports ready, leaving the Agent panel loading.
 */
public class RevalidateStaticFilter implements Filter {

    @Override
    public void init(FilterConfig config) {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest http = (HttpServletRequest) request;
        String path = http.getRequestURI().substring(http.getContextPath().length());
        boolean own = !path.startsWith("/web/static/") || path.startsWith("/web/static/office-editor/sdkjs-plugins/docsys-ai/")
                || path.startsWith("/web/static/office-editor/sdkjs/") || path.equals("/web/static/office-editor/plugins.json");
        if (own && path.matches(".*\\.(html?|js|css|json)")) {
            ((HttpServletResponse) response).setHeader("Cache-Control", "no-cache");
        }
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
