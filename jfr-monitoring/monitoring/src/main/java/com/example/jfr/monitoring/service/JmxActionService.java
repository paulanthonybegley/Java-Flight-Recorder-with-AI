package com.example.jfr.monitoring.service;

import com.example.jfr.common.AnomalyDecision;
import com.example.jfr.common.AvailableAction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.management.*;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.util.*;

@Service
public class JmxActionService {

    private final Map<String, String> serviceJmxUrls;

    public JmxActionService(
            @Value("${jmx.services:}") String jmxConfig,
            @Value("${jmx.service.url:service:jmx:rmi:///jndi/rmi://localhost:1099/order-service}") String defaultJmxUrl) {
        this.serviceJmxUrls = new HashMap<>();
        serviceJmxUrls.put("order-service", defaultJmxUrl);
        if (!jmxConfig.isBlank()) {
            for (var entry : jmxConfig.split(",")) {
                var parts = entry.split("=", 2);
                if (parts.length == 2) serviceJmxUrls.put(parts[0].trim(), parts[1].trim());
            }
        }
    }

    public List<AvailableAction> discoverActions() {
        return List.of(
            new AvailableAction("order-service", "setBatchEnabled(true)",
                "Enable batch processing to reduce per-request overhead"),
            new AvailableAction("order-service", "setBatchEnabled(false)",
                "Disable batch processing"),
            new AvailableAction("order-service", "processNow",
                "Trigger immediate processing of queued items")
        );
    }

    public void execute(AnomalyDecision decision) {
        var url = serviceJmxUrls.get(decision.serviceName());
        if (url == null) {
            System.out.println("No JMX URL for service: " + decision.serviceName());
            return;
        }
        try {
            var serviceUrl = new JMXServiceURL(url);
            try (var connector = JMXConnectorFactory.connect(serviceUrl)) {
                var connection = connector.getMBeanServerConnection();
                var objectName = new ObjectName(
                    "com.example.jfr.microservice:type=BatchProcessing,name=batchProcessing");

                if (decision.action().startsWith("setBatchEnabled")) {
                    boolean value = decision.action().contains("true");
                    connection.setAttribute(objectName, new Attribute("BatchEnabled", value));
                    System.out.println("Set BatchEnabled=" + value + " on " + decision.serviceName());
                } else if (decision.action().equals("processNow")) {
                    connection.invoke(objectName, "processNow", new Object[]{}, new String[]{});
                    System.out.println("Invoked processNow on " + decision.serviceName());
                }
            }
        } catch (Exception e) {
            System.out.println("Failed to execute JMX action: " + e.getMessage());
        }
    }
}
