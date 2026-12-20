package com.praxis.repository;

import com.praxis.domain.ExplanationDispute;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExplanationDisputeRepository extends JpaRepository<ExplanationDispute, UUID> {

    List<ExplanationDispute> findByUsernameOrderByCreatedAtDesc(String username);
}
