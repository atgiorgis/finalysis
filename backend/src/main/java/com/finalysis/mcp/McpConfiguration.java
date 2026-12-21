package com.finalysis.mcp;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** Registers {@link McpGate} on {@code /mcp}, right after the Host check (access) and the vault gate. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {

    @Bean
    FilterRegistrationBean<McpGate> mcpGate(McpSwitch mcp, McpRefusalLog refusals) {
        FilterRegistrationBean<McpGate> registration = new FilterRegistrationBean<>(new McpGate(mcp, refusals));
        registration.addUrlPatterns(McpGate.PATH, McpGate.PATH + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        registration.setName("mcpGate");
        return registration;
    }
}
