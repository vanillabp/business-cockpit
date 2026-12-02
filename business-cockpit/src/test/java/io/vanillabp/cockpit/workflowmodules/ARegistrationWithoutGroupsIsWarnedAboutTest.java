package io.vanillabp.cockpit.workflowmodules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.vanillabp.cockpit.bpms.api.protobuf.v1.BcEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.bpms.kafka.KafkaWorkflowModuleController;
import io.vanillabp.cockpit.exceptions.RestfulExceptionHandler;
import io.vanillabp.cockpit.util.microserviceproxy.MicroserviceProxyRegistry;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModule;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModuleRepository;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * A workflow module which registers without any group is hidden from every user. Its developer
 * most likely forgot the bean {@code WorkflowModuleDetailsProvider}, and nothing else tells them,
 * because the module itself works. So the cockpit logs a warning which names that bean.
 * <p>
 * A module registers again at every start. The warning is logged when such a registration is
 * stored, and not again for a registration which repeats what is stored already. This holds for
 * both versions of the REST API and for Kafka, which all end in the same service.
 * <p>
 * The controllers, the exception handler, the service and the registry of routes are the real
 * ones. Only MongoDB is a map.
 */
@ExtendWith(SuppressOutputExtension.class)
class ARegistrationWithoutGroupsIsWarnedAboutTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String V1 = io.vanillabp.cockpit.bpms.api.v1.BpmsApiController.BPMS_API_URL_PREFIX;

  private static final String V1_1 = io.vanillabp.cockpit.bpms.api.v1_1.BpmsApiController.BPMS_API_URL_PREFIX;

  private static final String WARNING_OF_MODULE = "The workflow module '%s' registered without any group it is "
      + "accessible to, so it is hidden from every user and no user can load its forms. Add a bean which "
      + "implements WorkflowModuleDetailsProvider to the workflow module and name the groups in "
      + "getAccessibleToGroups(): every candidate group of its user tasks and every group which may see "
      + "its cases.";

  private final Map<String, WorkflowModule> stored = new HashMap<>();

  private WorkflowModuleService service;

  private MockMvc client;

  @BeforeEach
  void setUp() throws Exception {

    final var workflowModules = mock(WorkflowModuleRepository.class);
    when(workflowModules.findById(anyString()))
        .thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.getArgument(0))));
    when(workflowModules.save(any(WorkflowModule.class))).thenAnswer(invocation -> {
      final WorkflowModule module = invocation.getArgument(0);
      stored.put(module.getId(), module);
      return module;
    });

    service = new WorkflowModuleService();
    set(WorkflowModuleService.class, service, "workflowModules", workflowModules);
    set(WorkflowModuleService.class, service, "microserviceProxyRegistry", new MicroserviceProxyRegistry());

    final var v1 = new io.vanillabp.cockpit.bpms.api.v1.BpmsApiController();
    set(io.vanillabp.cockpit.bpms.api.v1.BpmsApiController.class, v1, "workflowModuleService", service);
    final var v1_1 = new io.vanillabp.cockpit.bpms.api.v1_1.BpmsApiController();
    set(io.vanillabp.cockpit.bpms.api.v1_1.BpmsApiController.class, v1_1, "workflowModuleService", service);

    client = MockMvcBuilders
        .standaloneSetup(v1, v1_1)
        .setControllerAdvice(new RestfulExceptionHandler())
        .build();

  }

  @AfterEach
  void forgetTheHierarchies() {

    // the cache of hierarchies is shared by every test of this JVM
    stored.keySet().forEach(id -> GroupHierarchyService.putGroupHierarchy(id, Map.of()));

  }

  private static void set(
      final Class<?> declaringClass,
      final Object target,
      final String field,
      final Object value) throws Exception {

    final var declaredField = declaringClass.getDeclaredField(field);
    declaredField.setAccessible(true);
    declaredField.set(target, value);

  }

  private static Map<String, Object> aRegistration(
      final String id,
      final String uri) {

    final var registration = new LinkedHashMap<String, Object>();
    registration.put("id", id);
    registration.put("uri", uri);
    registration.put("taskProviderApiUriPath", "/api/v1/task-provider");
    return registration;

  }

  private void register(
      final String apiPrefix,
      final Map<String, Object> registration) throws Exception {

    final var answer = client
        .perform(post(apiPrefix
            + "/workflow-module/{id}", registration.get("id"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsString(registration)))
        .andReturn()
        .getResponse();
    assertEquals(HttpStatus.OK.value(), answer.getStatus(), answer.getContentAsString());

  }

  private void registerByKafka(
      final RegisterWorkflowModuleEvent.Builder registration) {

    new KafkaWorkflowModuleController(service).consumeWorkflowModuleEvent(new ConsumerRecord<>(
        "workflow-module", 0, 0, "key", BcEvent.newBuilder().setRegisterWorkflowModule(registration).build()
            .toByteArray()));

  }

  private static long warningsAbout(
      final CapturedOutput output,
      final String workflowModuleId) {

    final var warning = WARNING_OF_MODULE.formatted(workflowModuleId);
    return output
        .getAllOfThisTest()
        .lines()
        .filter(line -> line.contains(" WARN "))
        .filter(line -> line.contains(warning))
        .count();

  }

  @Test
  void aRegistrationWithoutGroupsIsWarnedAboutOnceByEachVersionOfTheRestApi(
      final CapturedOutput output) throws Exception {

    register(V1, aRegistration("by-v1", "http://module:8080"));
    register(V1_1, aRegistration("by-v1-1", "http://module:8080"));

    assertEquals(1, warningsAbout(output, "by-v1"), output.getAllOfThisTest());
    assertEquals(1, warningsAbout(output, "by-v1-1"), output.getAllOfThisTest());

  }

  @Test
  void aRegistrationWithAnEmptyListOfGroupsIsWarnedAbout(
      final CapturedOutput output) throws Exception {

    final var registration = aRegistration("empty", "http://module:8080");
    registration.put("accessibleToGroups", List.of());

    register(V1_1, registration);

    assertEquals(1, warningsAbout(output, "empty"), output.getAllOfThisTest());

  }

  @Test
  void aRegistrationWithoutGroupsByKafkaIsWarnedAbout(
      final CapturedOutput output) {

    registerByKafka(RegisterWorkflowModuleEvent
        .newBuilder()
        .setWorkflowModuleId("by-kafka")
        .setUri("http://module:8080"));

    assertEquals(1, warningsAbout(output, "by-kafka"), output.getAllOfThisTest());

  }

  @Test
  void aRepeatedRegistrationWhichChangesNothingIsNotWarnedAboutAgain(
      final CapturedOutput output) throws Exception {

    final var byV1 = aRegistration("repeated-by-v1", "http://module:8080");
    register(V1, byV1);
    register(V1, byV1);
    final var byV1_1 = aRegistration("repeated-by-v1-1", "http://module:8080");
    register(V1_1, byV1_1);
    register(V1_1, byV1_1);

    assertEquals(1, warningsAbout(output, "repeated-by-v1"), output.getAllOfThisTest());
    assertEquals(1, warningsAbout(output, "repeated-by-v1-1"), output.getAllOfThisTest());

    final var byKafka = RegisterWorkflowModuleEvent
        .newBuilder()
        .setWorkflowModuleId("repeated-by-kafka")
        .setUri("http://module:8080");
    registerByKafka(byKafka);
    registerByKafka(byKafka);

    assertEquals(1, warningsAbout(output, "repeated-by-kafka"), output.getAllOfThisTest());

  }

  @Test
  void aChangedRegistrationWhichStillNamesNoGroupIsWarnedAboutAgain(
      final CapturedOutput output) throws Exception {

    register(V1_1, aRegistration("moved", "http://module:8080"));
    register(V1_1, aRegistration("moved", "http://another-host:8080"));

    assertEquals(2, warningsAbout(output, "moved"), output.getAllOfThisTest());

  }

  @Test
  void aRegistrationWithGroupsIsNotWarnedAbout(
      final CapturedOutput output) throws Exception {

    final var registration = aRegistration("with-groups", "http://module:8080");
    registration.put("accessibleToGroups", List.of("LOAN_OFFICERS"));

    register(V1_1, registration);
    registerByKafka(RegisterWorkflowModuleEvent
        .newBuilder()
        .setWorkflowModuleId("with-groups-by-kafka")
        .setUri("http://module:8080")
        .addAccessibleToGroups("LOAN_OFFICERS"));

    assertTrue(stored.containsKey("with-groups"));
    assertTrue(stored.containsKey("with-groups-by-kafka"));
    assertTrue(
        output.getAllOfThisTest().lines().noneMatch(line -> line.contains("WorkflowModuleDetailsProvider")),
        output.getAllOfThisTest());

  }

}
