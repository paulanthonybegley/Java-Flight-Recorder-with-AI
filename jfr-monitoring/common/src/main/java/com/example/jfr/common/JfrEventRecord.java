package com.example.jfr.common;

import java.time.Instant;

public record JfrEventRecord(
    String serviceName,
    String eventType,
    Instant timestamp,
    double value,
    String unit
) {}
