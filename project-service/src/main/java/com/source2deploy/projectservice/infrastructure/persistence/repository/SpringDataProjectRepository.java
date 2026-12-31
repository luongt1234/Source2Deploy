package com.source2deploy.projectservice.infrastructure.persistence.repository;

import com.source2deploy.projectservice.infrastructure.persistence.entity.ProjectJpaEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface SpringDataProjectRepository extends JpaRepository<ProjectJpaEntity, UUID> {

    boolean existsByOwnerSubjectAndNameIgnoreCase(String ownerSubject, String name);

    boolean existsByOwnerSubjectAndNameIgnoreCaseAndIdNot(String ownerSubject, String name, UUID id);

    @Query(value = """
            SELECT p.* FROM projects p
            WHERE (:admin = true
                   OR p.owner_subject = :subject
                   OR EXISTS (
                       SELECT 1 FROM project_repository_grants g
                       WHERE g.project_id = p.id AND g.principal = :subject
                   ))
              AND (:status IS NULL OR p.status = :status)
              AND (:keyword IS NULL
                   OR lower(p.name) LIKE lower(concat('%', :keyword, '%'))
                   OR lower(p.repository_url) LIKE lower(concat('%', :keyword, '%')))
            ORDER BY p.created_at DESC, p.id DESC
            """,
            countQuery = """
            SELECT count(*) FROM projects p
            WHERE (:admin = true
                   OR p.owner_subject = :subject
                   OR EXISTS (
                       SELECT 1 FROM project_repository_grants g
                       WHERE g.project_id = p.id AND g.principal = :subject
                   ))
              AND (:status IS NULL OR p.status = :status)
              AND (:keyword IS NULL
                   OR lower(p.name) LIKE lower(concat('%', :keyword, '%'))
                   OR lower(p.repository_url) LIKE lower(concat('%', :keyword, '%')))
            """,
            nativeQuery = true)
    Page<ProjectJpaEntity> findAccessible(
            @Param("subject") String subject,
            @Param("admin") boolean admin,
            @Param("status") String status,
            @Param("keyword") String keyword,
            Pageable pageable);
}
