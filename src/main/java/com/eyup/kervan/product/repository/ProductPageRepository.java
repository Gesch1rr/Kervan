package com.eyup.kervan.product.repository;

import com.eyup.kervan.product.entity.Product;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;

// Repository fragment: Spring Data's findAll(spec, pageable) always runs a count query next to the page
// query. This one loads only the rows, so the service can take the total from the cache instead.
public interface ProductPageRepository {

    List<Product> findPage(Specification<Product> spec, Pageable pageable);
}
