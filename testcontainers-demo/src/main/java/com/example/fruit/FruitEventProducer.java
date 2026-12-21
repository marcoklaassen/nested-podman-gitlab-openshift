package com.example.fruit;

import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;

@ApplicationScoped
public class FruitEventProducer {

    @Channel("fruit-created-out")
    Emitter<FruitEvent> emitter;

    public void publish(FruitEvent event) {
        emitter.send(event);
    }
}
