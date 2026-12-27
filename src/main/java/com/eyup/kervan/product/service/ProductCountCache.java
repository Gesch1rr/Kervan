package com.eyup.kervan.product.service;

import com.eyup.kervan.product.dto.ProductCount;
import com.eyup.kervan.product.entity.Product;
import com.eyup.kervan.product.repository.ProductRepository;
import com.eyup.kervan.product.repository.ProductSpecifications;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

// Total number of active products, overall and per category, for the product list. The list is half of the
// browse traffic and its count query scans every matching row, so the total is kept in Redis.
//
// A separate bean, because a @Cacheable method called from inside ProductService would bypass the cache proxy.
// Text searches are not cached here: every search term would be its own key.
@Component
@RequiredArgsConstructor
public class ProductCountCache {

    public static final String CACHE_NAME = "product-counts";

    private static final String ALL = "'all'";
    private static final String BY_CATEGORY = "'category:' + #categoryId";

    private final ProductRepository productRepository;

    @Cacheable(cacheNames = CACHE_NAME, key = "#categoryId == null ? " + ALL + " : " + BY_CATEGORY)
    public ProductCount countActive(Long categoryId) {
        Specification<Product> spec = ProductSpecifications.isActive();
        if (categoryId != null) {
            spec = spec.and(ProductSpecifications.inCategory(categoryId));
        }
        return new ProductCount(productRepository.count(spec));
    }

    // Called when a product is created, deleted or moved in or out of this category.
    // Two single-key deletes; stock and price changes do not change the counts and do not come here.
    @Caching(evict = {
            @CacheEvict(cacheNames = CACHE_NAME, key = ALL),
            @CacheEvict(cacheNames = CACHE_NAME, key = BY_CATEGORY)
    })
    public void evict(Long categoryId) {
    }
}
