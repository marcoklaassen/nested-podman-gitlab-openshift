package com.example.fruit;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;

@Entity
public class Fruit extends PanacheEntity {

    @Column(nullable = false)
    public String name;

    public Fruit() {}

    public Fruit(String name) {
        this.name = name;
    }
}
