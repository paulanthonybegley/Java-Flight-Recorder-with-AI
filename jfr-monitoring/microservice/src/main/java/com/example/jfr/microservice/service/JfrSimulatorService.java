package com.example.jfr.microservice.service;

import com.example.jfr.common.JfrEventRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Random;

@Service
public class JfrSimulatorService {

    private final RestTemplate restTemplate;
    private final String monitoringUrl;
    private final String serviceName;
    private final Random random = new Random();

    public JfrSimulatorService(
            RestTemplate restTemplate,
            @Value("${monitoring.url:http://localhost:8081}") String monitoringUrl,
            @Value("${spring.application.name:microservice}") String serviceName) {
        this.restTemplate = restTemplate;
        this.monitoringUrl = monitoringUrl;
        this.serviceName = serviceName;
    }

    @Scheduled(fixedRate = 15_000)
    public void simulateJfrEvents() {
        var events = List.of(
            new JfrEventRecord(serviceName, "jdk.CPULoad", Instant.now(),
                15.0 + random.nextDouble() * 30, "percent"),
            new JfrEventRecord(serviceName, "jdk.GCUsage", Instant.now(),
                200 + random.nextDouble() * 800, "mb"),
            new JfrEventRecord(serviceName, "jdk.ThreadCount", Instant.now(),
                (double) (10 + random.nextInt(40)), "threads"),
            new JfrEventRecord(serviceName, "jdk.ActiveRecording", Instant.now(),
                random.nextDouble() * 100, "ms")
        );

        var batch = new com.example.jfr.common.JfrEventBatch(serviceName, events);
        try {
            restTemplate.postForEntity(monitoringUrl + "/api/events", batch, String.class);
        } catch (Exception e) {
            System.out.println("Monitoring service unreachable: " + e.getMessage());
        }
    }
}
