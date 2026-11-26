package com.DocSystem.agent.controller;

import com.DocSystem.agent.browser.BrowserService;
import com.DocSystem.entity.User;
import java.io.FileNotFoundException;
import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Serves PNG artifacts only to the authenticated owner of their chat. */
@RestController
@RequestMapping("/agent/browser/artifacts")
public class BrowserArtifactController {
    private final BrowserService browser;

    @Autowired
    public BrowserArtifactController(BrowserService browser) {
        this.browser = browser;
    }

    @GetMapping("/{chatSessionId}/{artifactId}")
    public void image(@PathVariable("chatSessionId") String chatSessionId,
            @PathVariable("artifactId") String artifactId,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        HttpSession session = request.getSession(false);
        Object user = session == null ? null : session.getAttribute("login_user");
        if (!(user instanceof User)) {
            response.sendError(401);
            return;
        }
        try {
            byte[] png = browser.readArtifact(((User) user).getName(), chatSessionId, artifactId);
            response.setContentType("image/png");
            response.setContentLength(png.length);
            response.setHeader("Content-Disposition", "inline; filename=\"browser-" + artifactId + ".png\"");
            response.getOutputStream().write(png);
        } catch (SecurityException e) {
            response.sendError(403);
        } catch (FileNotFoundException e) {
            response.sendError(404);
        }
    }
}
