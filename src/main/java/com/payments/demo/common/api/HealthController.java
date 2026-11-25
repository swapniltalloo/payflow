package com.payments.demo.common.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lightweight liveness endpoint for quick manual checks.
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public String checkHealth() {
        return "Payment backend is running!";
    }
}
