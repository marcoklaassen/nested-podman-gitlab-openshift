package com.example.fruit;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

@Path("/fruit-events")
@Produces(MediaType.APPLICATION_JSON)
public class FruitEventResource {

    @Inject
    FruitEventConsumer consumer;

    @GET
    public List<FruitEvent> listEvents() {
        return consumer.getAll();
    }
}
