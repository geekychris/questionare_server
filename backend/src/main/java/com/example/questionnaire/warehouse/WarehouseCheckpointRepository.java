package com.example.questionnaire.warehouse;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WarehouseCheckpointRepository extends JpaRepository<WarehouseCheckpoint, String> {
}
