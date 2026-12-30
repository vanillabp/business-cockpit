package io.vanillabp.cockpit.itest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.mongo.MongoDbProperties;
import io.vanillabp.cockpit.mongo.MongoDbProperties.Mode;
import io.vanillabp.cockpit.mongo.WriteConflictException;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Measures what the history costs. It is no test and runs only on request:
 *
 * <pre>
 * mvn -pl container -am test -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dtest=HistoryMeasurement -Dmeasure.history=true
 * </pre>
 *
 * <p>Everything goes over HTTP to a running cockpit, with {@code measure.clients} callers at once (8
 * by default). Each load runs three times: without a history, which is what the cockpit did before,
 * with the entry written after the change, and with both in one transaction, which is what the
 * cockpit does. The order of the three changes from round to round, and the first round only warms
 * up. The results go to {@code target/history-measurement.md}.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@EnabledIfSystemProperty(named = "measure.history", matches = "true")
class HistoryMeasurement extends ItestBase {

  private static final Path RESULTS = Path.of("target", "history-measurement.md");

  private static final int CLIENTS = Integer.getInteger("measure.clients", 8);

  private static final int TASKS = Integer.getInteger("measure.tasks", 1_000);

  private static final int ROUNDS = 4;

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private UserTaskService userTaskService;

  @Autowired
  private WorkflowlistService workflowlistService;

  /** How many transactions met another writer, in the run which is measured right now. */
  private final AtomicInteger conflicts = new AtomicInteger();

  private enum Way {
    WITHOUT_A_HISTORY,
    CHANGE_THEN_ENTRY,
    ONE_TRANSACTION
  }

  /** One run of a load. */
  private record Run(double requestsPerSecond, double medianMillis, double millisOf95Percent, int conflicts) {
  }

  /** One load: its name, and how it is sent for the task of the given number. */
  private record Load(String name, Function<String, Callable<Integer>> request) {
  }

  @Test
  void measure() throws Exception {

    write("# What the history costs, "
        + LocalDateTime.now());
    write("");
    write("%d requests per run, %d at once, one MongoDB node, the median of %d rounds."
        .formatted(TASKS, CLIENTS, ROUNDS - 1));
    write("");
    write("| Load | Way | Requests per second | Median ms | 95 % ms | Write conflicts |");
    write("|---|---|---|---|---|---|");

    final var module = unique("measured");
    registerWorkflowModule(module, "http://localhost:65000");
    final var martin = loginToGui(USER_MARTIN);

    final var loads = List.of(
        new Load("Report: a task is created", id -> () -> report(module, id, "/usertask/created", "Assign a driver")),
        new Load("Report: a task is changed", id -> () -> report(module, id, "/usertask/"
            + id
            + "/updated", "Assign another driver")),
        new Load("User: a note", id -> () -> guiPatch(martin, "/usertask/"
            + id
            + "/note", """
                { "text": "Waiting for the papers of %s" }
                """.formatted(id)).statusCode()),
        new Load("User: a claim", id -> () -> guiPatch(martin, "/usertask/"
            + id
            + "/claim", null).statusCode()));

    final var results = new java.util.LinkedHashMap<String, List<Run>>();
    for (var round = 0; round < ROUNDS; round++) {
      final var ways = new ArrayList<>(List.of(Way.values()));
      java.util.Collections.rotate(ways, round);
      for (final var way : ways) {
        use(way);
        final var ids = IntStream.range(0, TASKS).mapToObj(number -> unique("task")).toList();
        for (final var load : loads) {
          final var run = run(ids.stream().map(load.request()).toList());
          if (round > 0) {
            results.computeIfAbsent(load.name()
                + " | "
                + way, name -> new ArrayList<>()).add(run);
          }
        }
      }
    }
    loads.forEach(load -> Arrays.stream(Way.values()).forEach(way -> {
      final var name = load.name()
          + " | "
          + way;
      final var runs = results.get(name);
      write("| %s | %.0f | %.1f | %.1f | %d |".formatted(
          name, median(runs, Run::requestsPerSecond), median(runs, Run::medianMillis),
          median(runs, Run::millisOf95Percent), runs.stream().mapToInt(Run::conflicts).sum()));
    }));

    manyReportsAboutOneTask(module);
    sizeOfTheHistory();
    write("");
    write("=== MEASUREMENT DONE ===");

  }

  /** Every caller changes the same task, which is the only way to provoke write conflicts. */
  private void manyReportsAboutOneTask(
      final String module) throws Exception {

    write("");
    write("The same number of requests, all about one task:");
    write("");
    write("| Way | Requests per second | Median ms | 95 % ms | Write conflicts | Answered with 200 |");
    write("|---|---|---|---|---|---|");
    for (final var way : Way.values()) {
      use(way);
      final var id = unique("task");
      report(module, id, "/usertask/created", "Assign a driver");
      final var stored = new AtomicInteger();
      final var number = new AtomicLong();
      final var run = run(IntStream.range(0, TASKS).<Callable<Integer>>mapToObj(any -> () -> {
        final var status = report(module, id, "/usertask/"
            + id
            + "/updated",
            "Driver "
                + number.incrementAndGet());
        if (status == 200) {
          stored.incrementAndGet();
        }
        return 200;
      }).toList());
      write("| %s | %.0f | %.1f | %.1f | %d | %d of %d |".formatted(
          way, run.requestsPerSecond(), run.medianMillis(), run.millisOf95Percent(), run.conflicts(),
          stored.get(), TASKS));
    }

  }

  private void sizeOfTheHistory() {

    // the sizes on disk are the ones of the last checkpoint
    mongoTemplate.getMongoDatabaseFactory().getMongoDatabase("admin").runCommand(new Document("fsync", 1));
    final var stats = mongoTemplate
        .getDb()
        .runCommand(new Document("collStats", HistoryEntry.COLLECTION_NAME));
    final var count = ((Number) stats.get("count")).doubleValue();
    write("");
    write("%.0f entries. For 1000 entries: %.0f KB of documents, %.0f KB on disk, %.0f KB of indexes.".formatted(
        count,
        ((Number) stats.get("size")).doubleValue() / count * 1000 / 1024,
        ((Number) stats.get("storageSize")).doubleValue() / count * 1000 / 1024,
        ((Number) stats.get("totalIndexSize")).doubleValue() / count * 1000 / 1024));

  }

  private int report(
      final String module,
      final String id,
      final String path,
      final String title) {

    return bpmsV1_1(path, """
        {
          "id": "%s",
          "userTaskId": "%s",
          "timestamp": "%s",
          "initiator": "olivia",
          "workflowModuleId": "%s",
          "workflowId": "case-of-%s",
          "bpmnProcessId": "taxi-ride",
          "title": { "en": "%s", "de": "%s (de)" },
          "taskDefinition": "do-ride",
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          "candidateGroups": [ "accounting", "sales" ],
          "dueDate": "2027-02-01T12:00:00Z",
          "details": { "customer": { "name": "Anna", "city": "Vienna" }, "amount": 120.5, "tags": [ "a", "b" ] },
          "detailsFulltextSearch": "Anna Vienna"
        }
        """.formatted(unique("event"), id, isoNow(), module, id, title, title)).statusCode();

  }

  private Run run(
      final List<Callable<Integer>> requests) throws Exception {

    conflicts.set(0);
    final var millis = new double[requests.size()];
    final var begin = System.nanoTime();
    try (var clients = Executors.newFixedThreadPool(CLIENTS)) {
      final var sent = new ArrayList<java.util.concurrent.Future<?>>();
      for (var i = 0; i < requests.size(); i++) {
        final var number = i;
        sent.add(clients.submit(() -> {
          final var start = System.nanoTime();
          final var status = requests.get(number).call();
          millis[number] = (System.nanoTime() - start) / 1e6;
          if (status != 200) {
            throw new IllegalStateException("HTTP "
                + status);
          }
          return null;
        }));
      }
      for (final var one : sent) {
        one.get();
      }
    }
    final var seconds = (System.nanoTime() - begin) / 1e9;
    Arrays.sort(millis);
    return new Run(
        requests.size() / seconds, millis[millis.length / 2], millis[(int) (millis.length * 0.95)], conflicts.get());

  }

  private static double median(
      final List<Run> runs,
      final java.util.function.ToDoubleFunction<Run> value) {

    final var sorted = runs.stream().mapToDouble(value).sorted().toArray();
    return sorted[sorted.length / 2];

  }

  private void use(
      final Way way) {

    final var properties = new MongoDbProperties();
    properties.setMode(way == Way.ONE_TRANSACTION ? Mode.MONGODB_4_8 : Mode.AZURE_COSMOS_MONGO_4_2);
    final var history = new HistoryService(mongoTemplate, properties) {

      @Override
      public <R> R writeWithItsEntries(
          final Supplier<R> change,
          final Function<R, List<HistoryEntry>> entries) {

        if (way == Way.WITHOUT_A_HISTORY) {
          return change.get();
        }
        try {
          return super.writeWithItsEntries(change, entries);
        } catch (WriteConflictException e) {
          conflicts.incrementAndGet();
          throw e;
        }

      }

    };
    ReflectionTestUtils.setField(userTaskService, "history", history);
    ReflectionTestUtils.setField(workflowlistService, "history", history);

  }

  private static void write(
      final String line) {

    try {
      Files.createDirectories(RESULTS.getParent());
      Files.write(
          RESULTS, List.of(line), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }

  }

}
