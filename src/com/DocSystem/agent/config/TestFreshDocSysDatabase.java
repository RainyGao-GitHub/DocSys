package com.DocSystem.agent.config;

import com.DocSystem.controller.BaseController;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/** A fresh installer must leave committed business tables for the first administrator request. */
public class TestFreshDocSysDatabase {
    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("docsys-new-database-", ".sqlite");
        String url = "jdbc:sqlite:" + file;
        try {
            Method absolute = BaseController.class.getDeclaredMethod("getAbsoluteSqliteUrl", String.class);
            absolute.setAccessible(true);
            if (!url.equals(absolute.invoke(null, url))) throw new AssertionError("Absolute SQLite path changed");
            Method initialize = BaseController.class.getDeclaredMethod("initDBTables",
                    String.class, String.class, String.class, String.class);
            initialize.setAccessible(true);
            if (!Boolean.TRUE.equals(initialize.invoke(null, "sqlite", url, "", ""))) {
                throw new AssertionError("Database initialization failed");
            }
            try (Connection connection = DriverManager.getConnection(url); Statement query = connection.createStatement()) {
                for (String table : new String[]{"doc", "doc_auth", "doc_share", "doc_lock", "group_member",
                        "repos", "repos_auth", "role", "sys_config", "user", "user_group"}) {
                    try (ResultSet result = query.executeQuery("SELECT COUNT(*) FROM " + table)) {
                        if (!result.next()) throw new AssertionError("Missing committed table " + table);
                    }
                }
            }
            System.out.println("TestFreshDocSysDatabase: 11 committed business tables survive reconnect");
        } finally { Files.deleteIfExists(file); }
    }
}
