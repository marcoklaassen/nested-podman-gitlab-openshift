package com.example.fruit;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.reactive.messaging.Incoming;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

@ApplicationScoped
public class FruitEventConsumer {

    private final Queue<FruitEvent> events = new ConcurrentLinkedQueue<>();

    @Incoming("fruit-created-in")
    public void onEvent(FruitEvent event) {
        events.add(event);
        // Keep at most 100 events in memory for the demo
        while (events.size() > 100) {
            events.poll();
        }
    }

    public List<FruitEvent> getAll() {
        return List.copyOf(events);
    }
}
