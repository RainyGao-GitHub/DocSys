package com.DocSystem.agent.llm;

import javax.annotation.PostConstruct;

import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.DocSystem.service.SystemSettingService;

/**
 * AgentCloudSupport 的依赖注入桥（root 容器装配）。
 *
 * <p>商业版实现不是 Spring bean（websocket 包不在 root 扫描范围），由本桥在起动时把
 * SqlSessionFactory / SystemSettingService 递给它。实现缺失（开源构建）时静默跳过。</p>
 */
@Service
public class AgentCloudSupportBootstrap {

    private static final Logger log = LoggerFactory.getLogger(AgentCloudSupportBootstrap.class);

    @Autowired(required = false)
    private SqlSessionFactory sqlSessionFactory;

    @Autowired(required = false)
    private SystemSettingService systemSettingService;

    @PostConstruct
    public void wire() {
        try {
            AgentCloudSupportFactory.wire(sqlSessionFactory, systemSettingService);
        } catch (Throwable t) {
            log.warn("AgentCloudSupportBootstrap wire 失败: {}", t.getMessage());
        }
    }
}
