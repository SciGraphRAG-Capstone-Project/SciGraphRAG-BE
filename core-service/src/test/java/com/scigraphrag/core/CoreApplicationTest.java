package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;

class CoreApplicationTest {

    @Test
    void createsCoreApplication() {
        assertThat(new CoreApplication()).isNotNull();
        assertThat(SpringApplication.class).isNotNull();
    }
}
