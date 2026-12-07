package com.promptlab.unit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class ProdProfileConfigTest {

    @Test
    void prodProfileDisablesDocsDemoSeedingAndDefaultDbPassword() {
        YamlPropertiesFactoryBean prodYaml = new YamlPropertiesFactoryBean();
        prodYaml.setResources(new ClassPathResource("application-prod.yml"));
        Properties prod = prodYaml.getObject();
        assertThat(prod).isNotNull();
        assertThat(prod.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
        assertThat(prod.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("false");
        assertThat(prod.getProperty("promptlab.seed-demo-users")).isEqualTo("false");
        assertThat(prod.getProperty("spring.datasource.password")).isEqualTo("${PROMPTLAB_DB_PASSWORD}");

        YamlPropertiesFactoryBean devYaml = new YamlPropertiesFactoryBean();
        devYaml.setResources(new ClassPathResource("application.yml"));
        Properties dev = devYaml.getObject();
        assertThat(dev).isNotNull();
        assertThat(dev.getProperty("promptlab.seed-demo-users")).contains("true");
        assertThat(dev.getProperty("spring.datasource.password")).contains(":promptlab");
    }
}
