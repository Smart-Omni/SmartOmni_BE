package com.smartomni.ai.repository;

import com.smartomni.ai.entity.AiModelVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

@org.springframework.transaction.annotation.Transactional(readOnly = true)
public interface AiModelVersionRepository extends JpaRepository<AiModelVersion, Long>, JpaSpecificationExecutor<AiModelVersion> {
    List<AiModelVersion> findByTenantIdAndModelTypeOrderByTrainedAtDesc(Long tenantId, AiModelVersion.ModelType modelType);
    Optional<AiModelVersion> findByTenantIdAndModelTypeAndStatus(Long tenantId, AiModelVersion.ModelType modelType, AiModelVersion.ModelStatus status);
    Optional<AiModelVersion> findFirstByTenantIdAndModelTypeOrderByTrainedAtDescIdDesc(Long tenantId, AiModelVersion.ModelType modelType);
}
