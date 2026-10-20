package com.scigraphrag.core.config.security;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("prod")
@EnableConfigurationProperties({
    CoreSecurityProperties.class,
    AuthPolicyProperties.class,
    CoreEmailProperties.class
})
public class ProductionSecurityConfiguration {}
