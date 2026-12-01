package com.source2deploy.sourceservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SourceServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SourceServiceApplication.class, args);
    }
}
