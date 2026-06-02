package com.example.jfr.common;

import java.util.List;

public record JfrEventBatch(
    String serviceName,
    List<JfrEventRecord> events
) {}
