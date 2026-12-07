package io.vanillabp.cockpit.bpms.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.vanillabp.cockpit.bpms.api.v1.UserTaskMapperV1Impl;
import io.vanillabp.cockpit.bpms.api.v1.WorkflowMapperV1Impl;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskCreatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskMapperV1_1Impl;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowMapperV1_1Impl;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.users.model.PersonAndGroupMapper;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A report names a person by an id. The Kafka mappers take an empty id for nobody, because
 * Protobuf has no null for a string. The REST mappers of both versions do the same, so one report
 * gives the same state, whichever way it comes. Before, they took only a missing id for nobody and
 * stored a person with an empty id.
 */
@ExtendWith(SuppressOutputExtension.class)
class RestMappersTakeAnEmptyIdForNobodyTest {

  private PersonAndGroupMapper personAndGroupMapper;

  @BeforeEach
  void aPersonForEveryId() {

    personAndGroupMapper = mock(PersonAndGroupMapper.class);
    when(personAndGroupMapper.toModelPerson(anyString())).thenAnswer(invocation -> {
      final var person = new Person();
      person.setId(invocation.getArgument(0));
      return person;
    });

  }

  /** The person mapping of each of the four REST mappers. */
  private List<Function<String, Person>> theFourMappers() {

    final var userTasksV1 = new UserTaskMapperV1Impl();
    ReflectionTestUtils.setField(userTasksV1, "personAndGroupMapper", personAndGroupMapper);
    final var workflowsV1 = new WorkflowMapperV1Impl();
    ReflectionTestUtils.setField(workflowsV1, "personAndGroupMapper", personAndGroupMapper);
    final var userTasksV11 = new UserTaskMapperV1_1Impl();
    ReflectionTestUtils.setField(userTasksV11, "personAndGroupMapper", personAndGroupMapper);
    final var workflowsV11 = new WorkflowMapperV1_1Impl();
    ReflectionTestUtils.setField(workflowsV11, "personAndGroupMapper", personAndGroupMapper);
    return List.of(userTasksV1::toPerson, workflowsV1::toPerson, userTasksV11::toPerson, workflowsV11::toPerson);

  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {
      "", " "
  })
  void anIdWithoutTextIsNobody(
      final String id) {

    theFourMappers().forEach(toPerson -> assertNull(toPerson.apply(id)));

  }

  @Test
  void anIdIsAPerson() {

    theFourMappers().forEach(toPerson -> assertEquals("petra", toPerson.apply("petra").getId()));

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "", " "
  })
  void aNewTaskWithAnEmptyAssigneeIsNotAssigned(
      final String assignee) {

    final var mapper = new UserTaskMapperV1_1Impl();
    ReflectionTestUtils.setField(mapper, "personAndGroupMapper", personAndGroupMapper);
    final var event = new UserTaskCreatedEvent();
    event.setUserTaskId("task-1");
    event.setAssignee(assignee);

    assertNull(mapper.toNewTask(event).getAssignee());

  }

}
