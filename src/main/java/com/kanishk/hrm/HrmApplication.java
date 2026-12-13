package com.kanishk.hrm;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class HrmApplication {
    public static void main(String[] args) { SpringApplication.run(HrmApplication.class, args); }

    @Bean
    Clock systemClock() {
        return Clock.systemUTC();
    }
}
