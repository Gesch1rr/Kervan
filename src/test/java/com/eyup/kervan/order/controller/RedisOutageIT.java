package com.eyup.kervan.order.controller;

import com.eyup.kervan.AbstractIntegrationTest;
import com.eyup.kervan.cart.dto.AddCartItemRequest;
import com.eyup.kervan.cart.service.CartService;
import com.eyup.kervan.order.event.OrderRabbitConfig;
import com.eyup.kervan.user.entity.Role;
import com.eyup.kervan.user.service.UserService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Redis is paused, not stopped: connections stay open but nothing answers. That is the worst case, because
// every command has to run into its timeout. (Restarting would also change the mapped port.)
class RedisOutageIT extends AbstractIntegrationTest {

    private static final String ADDRESS = """
            {"shippingAddress":{"line1":"Atatürk Cad. No:1","city":"İstanbul","postalCode":"34000","country":"Türkiye"}}
            """;

    @Autowired
    @Qualifier("redisContainer")
    private GenericContainer<?> redis;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private UserService userService;

    @Autowired
    private CartService cartService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitListenerEndpointRegistry registry;

    private boolean paused;

    @AfterEach
    void bringRedisBack() {
        // all integration tests share this container
        if (paused) {
            resumeRedis();
        }
        registry.getListenerContainers().forEach(container -> container.stop());
    }

    @Test
    void catalogIsServedFromTheDatabase() throws Exception {
        Long category = createCategory();
        Long product = createProduct(category, 5);
        getProduct(product);

        pauseRedis();

        long start = System.nanoTime();
        getProduct(product);
        mockMvc.perform(get("/api/v1/products").param("categoryId", category.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        mockMvc.perform(get("/api/v1/categories")).andExpect(status().isOk());
        // Lettuce would wait 60 s per command by default
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void checkoutStillSucceedsAndPublishesItsEvent() throws Exception {
        Long product = createProduct(createCategory(), 5);
        Long user = userService.create(
                "outage-" + UUID.randomUUID() + "@test.local", "password123", "Outage User", Role.USER).id();
        cartService.addItem(user, new AddCartItemRequest(product, 2));
        amqpAdmin.purgeQueue(OrderRabbitConfig.QUEUE, false);
        registry.getListenerContainers().forEach(container -> container.start());

        pauseRedis();

        String body = mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", bearerToken(user, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ADDRESS))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Long order = JsonPath.<Number>read(body, "$.id").longValue();

        assertThat(jdbcTemplate.queryForObject("select stock from products where id = ?", Integer.class, product))
                .isEqualTo(3);
        // the consumer only confirms orders whose event was published
        await().atMost(Duration.ofSeconds(10)).until(() -> "CONFIRMED".equals(
                jdbcTemplate.queryForObject("select status from orders where id = ?", String.class, order)));
    }

    @Test
    void cachingResumesWhenRedisIsBack() throws Exception {
        Long product = createProduct(createCategory(), 5);
        pauseRedis();
        getProduct(product);

        resumeRedis();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            getProduct(product);
            assertThat(redisTemplate.hasKey("kervan:products::" + product)).isTrue();
        });
    }

    private void pauseRedis() {
        redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec();
        paused = true;
    }

    private void resumeRedis() {
        redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
        paused = false;
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions()
                .until(() -> redisTemplate.hasKey("ping") != null);
    }

    private void getProduct(Long id) throws Exception {
        mockMvc.perform(get("/api/v1/products/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
    }

    private Long createCategory() throws Exception {
        return create("/api/v1/categories", "{\"name\":\"Kategori %s\"}".formatted(UUID.randomUUID()));
    }

    private Long createProduct(Long category, int stock) throws Exception {
        return create("/api/v1/products", "{\"name\":\"Ürün %s\",\"price\":10.00,\"stock\":%d,\"categoryId\":%d}"
                .formatted(UUID.randomUUID(), stock, category));
    }

    private Long create(String url, String json) throws Exception {
        String body = mockMvc.perform(post(url)
                        .header("Authorization", bearerToken(1L, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(body, "$.id").longValue();
    }
}
