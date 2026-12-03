package com.example.cyclemartberemake;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class CyclemartBeRemakeApplication {

    public static void main(String[] args) {
        SpringApplication.run(CyclemartBeRemakeApplication.class, args);
    }
}
