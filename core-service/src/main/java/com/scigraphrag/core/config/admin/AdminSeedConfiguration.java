package com.scigraphrag.core.config.admin;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile({"local", "prod"})
@EnableConfigurationProperties(AdminSeedProperties.class)
public class AdminSeedConfiguration {}
