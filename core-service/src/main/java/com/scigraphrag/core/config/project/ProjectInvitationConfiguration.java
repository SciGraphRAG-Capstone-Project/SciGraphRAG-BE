package com.scigraphrag.core.config.project;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProjectInvitationProperties.class)
public class ProjectInvitationConfiguration {}
