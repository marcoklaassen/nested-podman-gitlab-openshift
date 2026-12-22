package com.example.fruit;

public class FruitEvent {

    public String eventType;
    public String fruitName;
    public long fruitId;
    public long timestamp;

    public FruitEvent() {}

    public static FruitEvent created(Fruit fruit) {
        FruitEvent e = new FruitEvent();
        e.eventType = "FruitCreated";
        e.fruitName = fruit.name;
        e.fruitId = fruit.id;
        e.timestamp = System.currentTimeMillis();
        return e;
    }
}
