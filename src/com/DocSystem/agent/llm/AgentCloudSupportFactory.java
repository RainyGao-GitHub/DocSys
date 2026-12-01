package com.DocSystem.agent.llm;

import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.DocSystem.common.Log;
import com.DocSystem.service.SystemSettingService;

/**
 * {@link AgentCloudSupport} 的软加载工厂。
 *
 * <p>实现类在商业版 websocket 包（不开源）。这里只持有一个类名字符串，
 * 加载失败（开源构建没有该类）时全局模型/额度功能整体停用，不影响编译与其余功能。</p>
 */
public final class AgentCloudSupportFactory {

    private static final Logger log = LoggerFactory.getLogger(AgentCloudSupportFactory.class);

    /** 商业版实现类名（Class.forName 字符串引用，勿改成 import） */
    private static final String IMPL_CLASS = "com.DocSystem.websocket.AgentCloudSupportImpl";

    private static volatile AgentCloudSupport instance;
    private static boolean loaded = false;

    private AgentCloudSupportFactory() {
    }

    /** 实现不可用（开源构建）→ null，调用方按"功能未启用"处理 */
    public static AgentCloudSupport getInstance() {
        if (!loaded) {
            synchronized (AgentCloudSupportFactory.class) {
                if (!loaded) {
                    instance = load();
                    loaded = true;
                }
            }
        }
        return instance;
    }

    /** Spring 起动时由 AgentCloudSupportBootstrap 调用（在首次 getInstance 之前） */
    static void wire(SqlSessionFactory sqlSessionFactory, SystemSettingService systemSettingService) {
        AgentCloudSupport impl = getInstance();
        if (impl != null) {
            try {
                impl.wire(sqlSessionFactory, systemSettingService);
            } catch (Throwable t) {
                Log.warn("AgentCloudSupport wire 失败: " + t.getMessage());
            }
        }
    }

    private static AgentCloudSupport load() {
        try {
            Class<?> clazz = Class.forName(IMPL_CLASS);
            return (AgentCloudSupport) clazz.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            log.info("AgentCloud 商业版实现不存在，全局大模型功能停用（开源构建的正常表现）");
            return null;
        }
    }
}
