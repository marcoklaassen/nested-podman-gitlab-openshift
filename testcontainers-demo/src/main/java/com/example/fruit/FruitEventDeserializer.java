package com.example.fruit;

import io.quarkus.kafka.client.serialization.ObjectMapperDeserializer;

public class FruitEventDeserializer extends ObjectMapperDeserializer<FruitEvent> {
    public FruitEventDeserializer() {
        super(FruitEvent.class);
    }
}
