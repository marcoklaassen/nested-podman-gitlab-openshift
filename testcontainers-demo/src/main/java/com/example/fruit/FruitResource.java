package com.example.fruit;

import io.quarkus.security.Authenticated;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

@Path("/fruits")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class FruitResource {

    @Inject
    FruitEventProducer producer;

    @GET
    public List<Fruit> list() {
        return Fruit.listAll();
    }

    @POST
    @Authenticated
    @Transactional
    public Fruit add(Fruit fruit) {
        fruit.persist();
        producer.publish(FruitEvent.created(fruit));
        return fruit;
    }
}
