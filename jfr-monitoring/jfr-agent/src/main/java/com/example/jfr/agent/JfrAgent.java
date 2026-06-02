package com.example.jfr.agent;

import com.example.jfr.common.JfrEventBatch;
import com.example.jfr.common.JfrEventRecord;

import jdk.jfr.consumer.RecordingStream;

import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;

public class JfrAgent {

    private static volatile Thread streamingThread;

    public static void premain(String args, Instrumentation inst) {
        startJfrStream(args);
    }

    public static void agentmain(String args, Instrumentation inst) {
        startJfrStream(args);
    }

    private static void startJfrStream(String args) {
        var config = parseArgs(args);
        var serviceName = config.getOrDefault("serviceName", "unknown");
        var targetUrl = config.getOrDefault("targetUrl", "http://localhost:8081/api/events");
        var recordingName = config.getOrDefault("recordingName", "jfr-agent-recording");

        streamingThread = new Thread(() -> {
            try { streamJfr(serviceName, targetUrl, recordingName); }
            catch (Exception e) { System.err.println("JFR stream failed: " + e.getMessage()); }
        },
            "jfr-streaming-thread");
        streamingThread.setDaemon(true);
        streamingThread.start();
    }

    private static void streamJfr(String serviceName, String targetUrl, String recordingName) {
        try (var rs = new RecordingStream()) {
            rs.setMaxAge(Duration.ofSeconds(30));
            rs.setMaxSize(100 * 1024 * 1024L);

            rs.onEvent("jdk.CPULoad", event -> {
                var record = new JfrEventRecord(serviceName, "jdk.CPULoad", Instant.now(),
                    event.getDouble("machineTotal") * 100, "percent");
                sendEvent(targetUrl, record);
            });

            rs.onEvent("jdk.GCUsage", event -> {
                var heapUsed = (event.getLong("heapUsed") / (1024.0 * 1024.0));
                var record = new JfrEventRecord(serviceName, "jdk.GCUsage", Instant.now(),
                    heapUsed, "mb");
                sendEvent(targetUrl, record);
            });

            rs.onEvent("jdk.ThreadCount", event -> {
                var record = new JfrEventRecord(serviceName, "jdk.ThreadCount", Instant.now(),
                    (double) event.getInt("activeCount"), "threads");
                sendEvent(targetUrl, record);
            });

            rs.start();
        } catch (Exception e) {
            System.err.println("JFR Agent error: " + e.getMessage());
        }
    }

    private static void sendEvent(String targetUrl, JfrEventRecord record) {
        try {
            var batch = new JfrEventBatch(record.serviceName(), java.util.List.of(record));
            var json = serializeToJson(batch);

            var url = URI.create(targetUrl).toURL();
            var conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(json.getBytes());
            }
            conn.getResponseCode();
            conn.disconnect();
        } catch (Exception e) {
            System.err.println("Failed to send event: " + e.getMessage());
        }
    }

    private static String serializeToJson(JfrEventBatch batch) {
        var sb = new StringBuilder();
        sb.append("{\"serviceName\":\"").append(batch.serviceName()).append("\",\"events\":[");
        var first = true;
        for (var e : batch.events()) {
            if (!first) sb.append(",");
            sb.append("{\"serviceName\":\"").append(e.serviceName()).append("\"")
              .append(",\"eventType\":\"").append(e.eventType()).append("\"")
              .append(",\"timestamp\":\"").append(e.timestamp()).append("\"")
              .append(",\"value\":").append(e.value())
              .append(",\"unit\":\"").append(e.unit()).append("\"}");
            first = false;
        }
        sb.append("]}");
        return sb.toString();
    }

    private static java.util.Map<String, String> parseArgs(String args) {
        var map = new java.util.HashMap<String, String>();
        if (args == null || args.isBlank()) return map;
        for (var pair : args.split(",")) {
            var parts = pair.split("=", 2);
            if (parts.length == 2) {
                map.put(parts[0].trim(), parts[1].trim());
            }
        }
        return map;
    }
}
