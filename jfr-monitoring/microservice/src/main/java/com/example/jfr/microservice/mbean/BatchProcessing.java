package com.example.jfr.microservice.mbean;

import org.springframework.jmx.export.annotation.ManagedAttribute;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.stereotype.Component;

@Component
@ManagedResource(
    objectName = "com.example.jfr.microservice:type=BatchProcessing,name=batchProcessing",
    description = "Controls batch processing in the microservice"
)
public class BatchProcessing implements BatchProcessingMBean {

    private volatile boolean batchEnabled = false;
    private volatile int batchSize = 100;

    @Override
    @ManagedAttribute(description = "Whether batch processing is enabled")
    public boolean isBatchEnabled() {
        return batchEnabled;
    }

    @Override
    @ManagedAttribute(description = "Enable or disable batch processing")
    public void setBatchEnabled(boolean enabled) {
        this.batchEnabled = enabled;
    }

    @Override
    @ManagedAttribute(description = "Current batch size")
    public int getBatchSize() {
        return batchSize;
    }

    @Override
    @ManagedAttribute(description = "Set the batch size")
    public void setBatchSize(int size) {
        this.batchSize = size;
    }

    @Override
    @ManagedOperation(description = "Trigger immediate batch processing")
    public void processNow() {
        System.out.println("Batch processing triggered at size " + batchSize);
    }
}
