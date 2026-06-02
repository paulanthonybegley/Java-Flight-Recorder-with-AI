package com.example.jfr.monitoring.controller;

import com.example.jfr.common.JfrEventBatch;
import com.example.jfr.common.JfrEventRecord;
import com.example.jfr.monitoring.repository.JfrEventStore;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/events")
public class JfrEventController {

    private final JfrEventStore eventStore;

    public JfrEventController(JfrEventStore eventStore) {
        this.eventStore = eventStore;
    }

    @PostMapping
    public void receiveEvents(@RequestBody JfrEventBatch batch) {
        eventStore.store(batch);
    }

    @GetMapping
    public Map<String, List<JfrEventRecord>> listEvents() {
        return eventStore.getAllEventsGrouped();
    }
}
