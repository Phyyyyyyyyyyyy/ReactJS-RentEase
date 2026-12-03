package com.rentease;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import com.rentease.config.AppConfig;

/** Start the RentEase server: `mvnw spring-boot:run`, or `java -jar target/rentease-api.jar`. */
@SpringBootApplication
public class RentEaseApplication {

    public static void main(String[] args) {
        AppConfig config = AppConfig.load();
        SpringApplication app = new SpringApplication(RentEaseApplication.class);
        // PORT and HOST come from the same settings as the Node backend (.env or the environment).
        app.setDefaultProperties(Map.of("server.port", String.valueOf(config.port), "server.address", config.host));
        app.run(args);
    }
}
