package com.example.questionnaire.migration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MigrationConfig {

    /** Static so it is created before the rest of the configuration (it must run before Hibernate). */
    @Bean
    public static LegacyRenameProcessor legacyRenameProcessor() {
        return new LegacyRenameProcessor();
    }
}
