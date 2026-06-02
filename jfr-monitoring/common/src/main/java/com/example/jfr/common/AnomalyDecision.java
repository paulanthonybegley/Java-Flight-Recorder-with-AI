package com.example.jfr.common;

public record AnomalyDecision(
    String serviceName,
    String action,
    String reason
) {}
