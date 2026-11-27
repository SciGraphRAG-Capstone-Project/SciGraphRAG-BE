package com.scigraphrag.core.config.paper;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaperProcessingProperties.class)
public class PaperProcessingConfiguration {}
