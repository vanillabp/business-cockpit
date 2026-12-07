package io.vanillabp.cockpit.bpms.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import io.vanillabp.cockpit.util.microserviceproxy.MicroserviceProxyRegistry;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;
import io.vanillabp.cockpit.workflowmodules.WorkflowModuleService;
import io.vanillabp.cockpit.workflowmodules.model.GroupHierarchy;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModule;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModuleRepository;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Version 1 of the BPMS API has no field for the group hierarchy of a workflow module, version 1.1
 * has. During a rolling update an old instance of a module may still register over version 1,
 * while a new instance has stored a hierarchy over version 1.1. The registration over version 1
 * keeps that hierarchy, in the database and in the memory of the node. Before, it stored "no
 * hierarchy", and the users lost every group the hierarchy gave them.
 */
@ExtendWith(SuppressOutputExtension.class)
class ARegistrationKeepsTheGroupHierarchyTest {

  private static final Map<String, List<String>> HIERARCHY = Map.of("TEAM_LEAD", List.of("TEAM_MEMBER"));

  /** The memory of the hierarchies is shared by every test, so each module has an id of its own. */
  private final String moduleId = "module-"
      + UUID.randomUUID();

  private WorkflowModuleRepository workflowModules;

  private BpmsApiController controller;

  @BeforeEach
  void setUp() {

    workflowModules = mock(WorkflowModuleRepository.class);
    when(workflowModules.save(any(WorkflowModule.class))).thenAnswer(invocation -> invocation.getArgument(0));

    final var service = new WorkflowModuleService();
    ReflectionTestUtils.setField(service, "workflowModules", workflowModules);
    ReflectionTestUtils.setField(service, "microserviceProxyRegistry", mock(MicroserviceProxyRegistry.class));

    controller = new BpmsApiController();
    ReflectionTestUtils.setField(controller, "workflowModuleService", service);

  }

  /** What a module stored over version 1.1. */
  private WorkflowModule storedWithAHierarchy() {

    final var stored = WorkflowModule.withId(moduleId);
    stored.setUri("http://app:8080");
    stored.setTaskProviderApiUriPath("/tasks");
    stored.setWorkflowProviderApiUriPath("/workflows");
    stored.setAccessibleToGroups(List.of("TEAM_MEMBER"));
    stored.setGroupHierarchy(HIERARCHY
        .entrySet()
        .stream()
        .map(entry -> new GroupHierarchy(entry.getKey(), entry.getValue()))
        .toList());
    return stored;

  }

  private int registerOverVersion1(
      final String uri) {

    return controller
        .registerWorkflowModule(moduleId, new RegisterWorkflowModuleEvent()
            .uri(uri)
            .taskProviderApiUriPath("/tasks")
            .workflowProviderApiUriPath("/workflows")
            .accessibleToGroups(List.of("TEAM_MEMBER")))
        .getStatusCode()
        .value();

  }

  private Object hierarchyInMemory() {

    return new GroupHierarchyService().getGroupHierarchies().get(moduleId);

  }

  @Test
  void theSameRegistrationOverVersion1ChangesNothing() {

    when(workflowModules.findById(moduleId)).thenReturn(Optional.of(storedWithAHierarchy()));

    assertThat(registerOverVersion1("http://app:8080")).isEqualTo(HttpStatus.OK.value());

    verify(workflowModules, never()).save(any(WorkflowModule.class));

  }

  @Test
  void aChangedRegistrationOverVersion1KeepsTheStoredHierarchy() {

    when(workflowModules.findById(moduleId)).thenReturn(Optional.of(storedWithAHierarchy()));

    assertThat(registerOverVersion1("http://moved:8080")).isEqualTo(HttpStatus.OK.value());

    final var saved = ArgumentCaptor.forClass(WorkflowModule.class);
    verify(workflowModules).save(saved.capture());
    assertThat(saved.getValue().getUri()).isEqualTo("http://moved:8080");
    assertThat(saved.getValue().getGroupHierarchy())
        .containsExactly(new GroupHierarchy("TEAM_LEAD", List.of("TEAM_MEMBER")));
    assertThat(hierarchyInMemory()).isEqualTo(HIERARCHY);

  }

  @Test
  void aFirstRegistrationOverVersion1StoresNoHierarchy() {

    when(workflowModules.findById(moduleId)).thenReturn(Optional.empty());

    assertThat(registerOverVersion1("http://app:8080")).isEqualTo(HttpStatus.OK.value());

    final var saved = ArgumentCaptor.forClass(WorkflowModule.class);
    verify(workflowModules).save(saved.capture());
    assertThat(saved.getValue().getGroupHierarchy()).isNull();
    assertThat(hierarchyInMemory()).isNull();

  }

}
