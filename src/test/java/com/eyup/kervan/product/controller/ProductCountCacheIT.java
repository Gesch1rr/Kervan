package com.eyup.kervan.product.controller;

import com.eyup.kervan.AbstractIntegrationTest;
import com.eyup.kervan.common.dto.PageResponse;
import com.eyup.kervan.product.dto.ProductFilter;
import com.eyup.kervan.product.dto.ProductResponse;
import com.eyup.kervan.product.service.ProductService;
import com.eyup.kervan.user.entity.Role;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProductCountCacheIT extends AbstractIntegrationTest {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ProductService productService;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void secondListTakesTheTotalFromRedisInsteadOfCounting() throws Exception {
        Long cat = createCategory();
        createProduct(cat);
        createProduct(cat);
        createProduct(cat);
        PageRequest firstTwo = PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "createdAt"));

        // first call: page query + count query, and the count is written to Redis
        productService.list(new ProductFilter(cat, null), firstTwo);
        assertThat(redisTemplate.hasKey(countKey(cat))).isTrue();

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            PageResponse<ProductResponse> page = productService.list(new ProductFilter(cat, null), firstTwo);
            assertThat(page.content()).hasSize(2);
            assertThat(page.totalElements()).isEqualTo(3);
            assertThat(page.totalPages()).isEqualTo(2);
            // only the page query; the count came from the cache
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void createAndDeleteRefreshTheCachedTotal() throws Exception {
        Long cat = createCategory();
        createProduct(cat);
        assertTotal(cat, 1);

        Long second = createProduct(cat);
        assertTotal(cat, 2);

        mockMvc.perform(delete("/api/v1/products/{id}", second).header("Authorization", adminToken()))
                .andExpect(status().isNoContent());
        assertTotal(cat, 1);
    }

    @Test
    void movingAProductUpdatesBothCategoryTotals() throws Exception {
        Long from = createCategory();
        Long to = createCategory();
        Long id = createProduct(from);
        createProduct(from);
        assertTotal(from, 2);
        assertTotal(to, 0);

        mockMvc.perform(put("/api/v1/products/{id}", id)
                        .header("Authorization", adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Taşınan %s","price":19.90,"categoryId":%d,"version":0}
                                """.formatted(suffix(), to)))
                .andExpect(status().isOk());

        assertTotal(from, 1);
        assertTotal(to, 1);
    }

    @Test
    void textSearchIsCountedInTheDatabaseAndNotCached() throws Exception {
        Long cat = createCategory();
        createProduct(cat);

        mockMvc.perform(get("/api/v1/products").param("categoryId", cat.toString()).param("q", "yok-boyle-urun"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        assertThat(redisTemplate.hasKey(countKey(cat))).isFalse();
    }

    // Evictions run after the commit; like ProductCacheIT, wait briefly instead of assuming they are done.
    private void assertTotal(Long categoryId, int expected) {
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
                mockMvc.perform(get("/api/v1/products").param("categoryId", categoryId.toString()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.totalElements").value(expected)));
    }

    private static String countKey(Long categoryId) {
        return "kervan:product-counts::category:" + categoryId;
    }

    private String adminToken() {
        return bearerToken(1L, Role.ADMIN);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private Long createCategory() throws Exception {
        String body = mockMvc.perform(post("/api/v1/categories")
                        .header("Authorization", adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Kategori %s\"}".formatted(suffix())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(body, "$.id").longValue();
    }

    private Long createProduct(Long categoryId) throws Exception {
        String body = mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Ürün %s","price":19.90,"stock":5,"categoryId":%d}
                                """.formatted(suffix(), categoryId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(body, "$.id").longValue();
    }
}
