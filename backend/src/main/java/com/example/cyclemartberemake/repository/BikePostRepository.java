package com.example.cyclemartberemake.repository;

import com.example.cyclemartberemake.entity.BikeBrand;
import com.example.cyclemartberemake.entity.BikePost;
import com.example.cyclemartberemake.entity.City;
import com.example.cyclemartberemake.entity.PostStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BikePostRepository extends JpaRepository<BikePost, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bp FROM BikePost bp WHERE bp.id = :id")
    Optional<BikePost> findByIdWithLock(@Param("id") Long id);

    List<BikePost> findByPostStatus(PostStatus postStatus);

    Page<BikePost> findByPostStatus(PostStatus status, Pageable pageable);

    long countByPostStatus(PostStatus status);

    @Query("SELECT bp FROM BikePost bp " +
            "LEFT JOIN bp.prioritySubscriptions ps ON ps.isActive = true AND ps.endDate >= CURRENT_TIMESTAMP " +
            "LEFT JOIN ps.priorityPackage pkg " +
            "WHERE bp.postStatus = :status " +
            "ORDER BY CASE " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.PLATINUM THEN 3 " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.GOLD THEN 2 " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.SILVER THEN 1 " +
            "  ELSE 0 END DESC")
    Page<BikePost> findApprovedPostsWithPriority(@Param("status") PostStatus status, Pageable pageable);

    Page<BikePost> findByUserId(Long userId, Pageable pageable);

    Page<BikePost> findByUserIdAndPostStatus(Long userId, PostStatus postStatus, Pageable pageable);

    @Query("SELECT bp FROM BikePost bp " +
            "LEFT JOIN bp.prioritySubscriptions ps ON ps.isActive = true AND ps.endDate >= CURRENT_TIMESTAMP " +
            "LEFT JOIN ps.priorityPackage pkg " +
            "WHERE (:keyword IS NULL OR LOWER(bp.title) LIKE LOWER(CONCAT('%', :keyword, '%')) OR LOWER(bp.description) LIKE LOWER(CONCAT('%', :keyword, '%'))) AND " +
            "(:minPrice IS NULL OR bp.price >= :minPrice) AND " +
            "(:maxPrice IS NULL OR bp.price <= :maxPrice) AND " +
            "(:brand IS NULL OR bp.brand = :brand) AND " +
            "(:city IS NULL OR bp.city = :city) AND " +
            "(:categoryId IS NULL OR bp.category.id = :categoryId) AND " +
            "bp.postStatus = 'APPROVED' " +
            "ORDER BY CASE " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.PLATINUM THEN 3 " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.GOLD THEN 2 " +
            "  WHEN pkg.priorityLevel = com.example.cyclemartberemake.entity.PriorityLevel.SILVER THEN 1 " +
            "  ELSE 0 END DESC")
    Page<BikePost> searchPostsWithPriority(@Param("keyword") String keyword,
                                           @Param("minPrice") Double minPrice,
                                           @Param("maxPrice") Double maxPrice,
                                           @Param("brand") BikeBrand brand,
                                           @Param("city") City city,
                                           @Param("categoryId") Integer categoryId,
                                           Pageable pageable);

    @Query("SELECT bp FROM BikePost bp " +
            "WHERE (:keyword IS NULL OR LOWER(bp.title) LIKE LOWER(CONCAT('%', :keyword, '%')) OR LOWER(bp.description) LIKE LOWER(CONCAT('%', :keyword, '%'))) AND " +
            "(:minPrice IS NULL OR bp.price >= :minPrice) AND " +
            "(:maxPrice IS NULL OR bp.price <= :maxPrice) AND " +
            "(:brand IS NULL OR bp.brand = :brand) AND " +
            "(:city IS NULL OR bp.city = :city) AND " +
            "(:categoryId IS NULL OR bp.category.id = :categoryId) AND " +
            "bp.postStatus = 'APPROVED'")
    Page<BikePost> searchApprovedPosts(@Param("keyword") String keyword,
                                       @Param("minPrice") Double minPrice,
                                       @Param("maxPrice") Double maxPrice,
                                       @Param("brand") BikeBrand brand,
                                       @Param("city") City city,
                                       @Param("categoryId") Integer categoryId,
                                       Pageable pageable);
}
