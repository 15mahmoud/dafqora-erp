package com.businessos;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/**
 * BusinessOS - Main Application Entrypoint.
 * Modular Monolith architecture supporting multi-tenant Arabic-first retail operations.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class BusinessOsApplication {

    public static void main(String[] args) {
        SpringApplication.run(BusinessOsApplication.class, args);
    }
}
