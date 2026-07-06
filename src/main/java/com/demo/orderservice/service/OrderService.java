package com.demo.orderservice.service;

import com.demo.orderservice.model.Order;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class OrderService {

    private final Map<Long, Order> store = new ConcurrentHashMap<>();
    private final AtomicLong idGenerator = new AtomicLong(1);

    public OrderService() {
        create(new Order(null, "Laptop", 1, 899.99));
        create(new Order(null, "Keyboard", 2, 45.50));
    }

    public List<Order> findAll() {
        return List.copyOf(store.values());
    }

    public Optional<Order> findById(Long id) {
        return Optional.ofNullable(store.get(id));
    }

    public Order create(Order order) {
        long id = idGenerator.getAndIncrement();
        order.setId(id);
        store.put(id, order);
        return order;
    }

    public boolean delete(Long id) {
        return store.remove(id) != null;
    }
}
