package com.scigraphrag.core.config.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ProjectJsonConfiguration {
    @Bean
    ObjectMapper projectObjectMapper() {
        return new ObjectMapper().findAndRegisterModules();
    }
}
