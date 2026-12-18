package com.domesly.supplierwebhook;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SupplierWebhookApplication {
    public static void main(String[] args) {
        SpringApplication.run(SupplierWebhookApplication.class, args);
    }
}
