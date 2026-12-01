package com.mcc.webagent.config;

import com.mcc.webagent.strategy.site.LinuxAtomicSymlinkStrategy;
import com.mcc.webagent.strategy.site.SiteLinkStrategy;
import com.mcc.webagent.strategy.site.WindowsCopyLinkStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;

/**
 * 站点 {@code current} 版本切换策略自动装配配置类。
 * Linux 生产环境使用原子软链切换，Windows 本地开发环境自动降级为目录镜像切换。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
public class SiteLinkConfig {

    /**
     * 根据运行操作系统注册对应的站点版本切换策略实现。
     */
    @Bean
    public SiteLinkStrategy siteLinkStrategy() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return new WindowsCopyLinkStrategy();
        }
        return new LinuxAtomicSymlinkStrategy();
    }
}
