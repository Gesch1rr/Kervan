package com.eyup.kervan.product.repository;

import com.eyup.kervan.product.entity.Product;
import jakarta.persistence.EntityGraph;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.query.QueryUtils;

import java.util.List;

// Spring Data finds this class by its name: fragment interface + "Impl".
class ProductPageRepositoryImpl implements ProductPageRepository {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public List<Product> findPage(Specification<Product> spec, Pageable pageable) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Product> query = cb.createQuery(Product.class);
        Root<Product> root = query.from(Product.class);
        Predicate predicate = spec.toPredicate(root, query, cb);
        if (predicate != null) {
            query.where(predicate);
        }
        query.orderBy(QueryUtils.toOrders(pageable.getSort(), root, cb));

        // Joins the category into the page query; without it every row would trigger its own category select (N+1).
        EntityGraph<Product> withCategory = entityManager.createEntityGraph(Product.class);
        withCategory.addAttributeNodes("category");

        return entityManager.createQuery(query)
                .setHint("jakarta.persistence.fetchgraph", withCategory)
                .setFirstResult(Math.toIntExact(pageable.getOffset()))
                .setMaxResults(pageable.getPageSize())
                .getResultList();
    }
}
