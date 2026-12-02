package io.vanillabp.cockpit.workflowmodules.model;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

/**
 * Reads and writes the documents of the registered workflow modules. Which modules a user may see
 * is read by {@code WorkflowModuleService}, from one query for the list and the single module.
 */
@Repository
public interface WorkflowModuleRepository extends MongoRepository<WorkflowModule, String> {
}
