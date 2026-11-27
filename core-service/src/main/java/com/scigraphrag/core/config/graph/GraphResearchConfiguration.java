package com.scigraphrag.core.config.graph;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GraphResearchProperties.class)
public class GraphResearchConfiguration {}
