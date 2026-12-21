package com.example.fruit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;

@ApplicationScoped
public class FruitEventProducer {

    @Channel("fruit-created-out")
    Emitter<FruitEvent> emitter;

    // NOT_SUPPORTED suspends the caller's JTA transaction so the reactive
    // Kafka emitter ack (which runs on a separate thread) doesn't collide
    // with the transaction commit, preventing XA_RBROLLBACK / 500 errors.
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    public void publish(FruitEvent event) {
        emitter.send(event);
    }
}
