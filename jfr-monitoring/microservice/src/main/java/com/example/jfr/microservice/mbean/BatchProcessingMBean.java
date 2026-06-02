package com.example.jfr.microservice.mbean;

public interface BatchProcessingMBean {

    boolean isBatchEnabled();

    void setBatchEnabled(boolean enabled);

    int getBatchSize();

    void setBatchSize(int size);

    void processNow();
}
