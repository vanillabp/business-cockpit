package io.vanillabp.cockpit.extension.transport;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vanillabp.cockpit.bpms.api.v1_1.ApiClient;
import io.vanillabp.cockpit.bpms.api.v1_1.ApiException;
import io.vanillabp.cockpit.bpms.api.v1_1.ApiResponse;
import io.vanillabp.cockpit.bpms.api.v1_1.BpmsApi;
import io.vanillabp.cockpit.bpms.api.v1_1.BpmsApiPath;
import io.vanillabp.cockpit.extension.config.ConfigurationKeys;
import io.vanillabp.cockpit.extension.config.RestTransportConfiguration;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.spi.observability.CockpitStep;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.spi.observability.DebugTrail;

/**
 * Reports events to the cockpit server over its REST API, version 1.1.
 * <p>
 * The client is the one generated from the cockpit's own OpenAPI document, so the payloads
 * cannot drift from what the server accepts. It sends with the JDK's own HTTP client, so the
 * transport brings no HTTP library into the workflow module.
 * <p>
 * What stands between the workflow module and the server is configured too: a proxy, a
 * certificate its own authority signed, an authorization server issuing the token. Where nothing
 * of that is configured, the client keeps the stack it was generated with.
 * <p>
 * What the server answers decides what happens to the outbox entry. A status which says "not
 * now", meaning the server is unavailable or asks to slow down, gives the entry back with the
 * time the server named. A status which says "not like this", meaning anything else the client
 * is blamed for, ends the entry. The same bytes would be refused again, and an entry retried
 * forever hides the report which is actually broken. A status which says "never", meaning the
 * server does not handle this kind of report at all, ends the entry as well. Everything else is
 * repeated.
 */
public class RestTransport implements BusinessCockpitTransport {

  private static final Logger logger = LoggerFactory.getLogger(RestTransport.class);

  /** The header in which a server says how long it will be unavailable. */
  static final String RETRY_AFTER_HEADER = "Retry-After";

  /** The role the cockpit server asks of every caller of its BPMS API. */
  static final String BPMS_API_ROLE = "BPMS-API";

  /** How much of what the server wrote into a refusal goes into the message. */
  static final int MAXIMUM_REASON_LENGTH = 300;

  /** What the generated client says where no answer came at all, for example a refused connection. */
  private static final int NO_ANSWER = 0;

  private static final int FIRST_CLIENT_ERROR = 400;

  private static final int BAD_REQUEST = 400;

  private static final int UNAUTHORIZED = 401;

  private static final int FORBIDDEN = 403;

  private static final int REQUEST_TIMEOUT = 408;

  private static final int TOO_MANY_REQUESTS = 429;

  private static final int FIRST_SERVER_ERROR = 500;

  private static final int NOT_IMPLEMENTED = 501;

  private static final int SERVICE_UNAVAILABLE = 503;

  /**
   * What a server answers for a path it does not know: 404, or 405 where it knows the path for
   * another method only, or 501.
   */
  private static final Set<Integer> THE_PATH_IS_UNKNOWN = Set.of(404, 405, NOT_IMPLEMENTED);

  private final BpmsApi api;

  private final String baseUrl;

  /**
   * Creates the transport and its own REST client.
   *
   * @param configuration Where the server is and how to authenticate
   */
  public RestTransport(
      final RestTransportConfiguration configuration) {

    this.baseUrl = configuration.baseUrl();
    final var client = new ApiClient();
    client.setHttpClientBuilder(RestClientSetup.httpClientOf(configuration));
    client.setObjectMapper(RestClientSetup.objectMapper());
    // the path of the API comes with the client, from the server URL of the OpenAPI file it was
    // generated from, so base-url is the address of the cockpit only
    client
        .updateBaseUri(
            baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1) + BpmsApiPath.PATH
                : baseUrl + BpmsApiPath.PATH);
    client.setReadTimeout(RestClientSetup.readTimeoutOf(configuration));
    final var proxyAuthorization = RestClientSetup.proxyAuthorizationOf(configuration.proxy());
    final var tokens = configuration.oauth() == null ? null : new OAuthTokens(configuration);
    final var basic = (tokens == null) && configuration.authenticates()
        ? RestClientSetup.basic(configuration.username(), configuration.password())
        : null;
    client
        .setRequestInterceptor(
            request -> {
              if (proxyAuthorization != null) {
                request.header("Proxy-Authorization", proxyAuthorization);
              }
              if (tokens != null) {
                request.header("Authorization", tokens.authorization());
              } else if (basic != null) {
                request.header("Authorization", basic);
              }
            });
    this.api = new BpmsApi(client);

  }

  /**
   * Creates the transport on a REST client which already exists.
   *
   * @param api A client built elsewhere, which is what a test pointing at its own HTTP server
   *          hands in
   * @param baseUrl The address of the server, used only to name it in messages
   */
  public RestTransport(
      final BpmsApi api,
      final String baseUrl) {

    this.api = api;
    this.baseUrl = baseUrl;

  }

  @Override
  public String describe() {

    return "the cockpit server's REST API at %s".formatted(baseUrl);

  }

  @Override
  public void publishUserTaskEvent(
      final UserTaskEvent event) {

    send(
        "user task '%s' as %s".formatted(event.getUserTaskId(), event.getEventKind()),
        () -> {
          switch (event.getEventKind()) {
            case CREATED -> api.userTaskCreatedEvent(UserTaskRestMapper.mapCreated(event));
            case UPDATED -> api
                .userTaskUpdatedEvent(event.getUserTaskId(), UserTaskRestMapper.mapUpdated(event));
            case COMPLETED -> api
                .userTaskCompletedEvent(
                    event.getUserTaskId(), UserTaskRestMapper.mapCompleted(event));
            case CANCELED -> api
                .userTaskCancelledEvent(
                    event.getUserTaskId(), UserTaskRestMapper.mapCancelled(event));
            case SUSPENDED -> api
                .userTaskSuspendedEvent(
                    event.getUserTaskId(), UserTaskRestMapper.mapSuspended(event));
            case ACTIVATED -> api
                .userTaskActivatedEvent(
                    event.getUserTaskId(), UserTaskRestMapper.mapActivated(event));
          }
        });

  }

  @Override
  public void publishWorkflowEvent(
      final WorkflowEvent event) {

    send(
        "workflow '%s' as %s".formatted(event.getWorkflowId(), event.getEventKind()),
        () -> {
          switch (event.getEventKind()) {
            case CREATED -> api.workflowCreatedEvent(WorkflowRestMapper.mapCreated(event));
            case UPDATED -> api
                .workflowUpdatedEvent(event.getWorkflowId(), WorkflowRestMapper.mapUpdated(event));
            case COMPLETED -> api
                .workflowCompletedEvent(
                    event.getWorkflowId(), WorkflowRestMapper.mapCompleted(event));
            case CANCELLED -> api
                .workflowCancelledEvent(
                    event.getWorkflowId(), WorkflowRestMapper.mapCancelled(event));
            case SUSPENDED -> api
                .workflowSuspendedEvent(
                    event.getWorkflowId(), WorkflowRestMapper.mapSuspended(event));
            case ACTIVATED -> api
                .workflowActivatedEvent(
                    event.getWorkflowId(), WorkflowRestMapper.mapActivated(event));
          }
        });

  }

  /**
   * A cockpit of version 1.0 does not know the path of this report. It answers with one of the
   * statuses of {@link #THE_PATH_IS_UNKNOWN}. If it is configured with the shell of a user interface,
   * it answers every unknown path with 200 and that page, so a page is taken for the same answer. It
   * will do so until somebody updates it. The entry is dropped then with one warning, and its outbox
   * entry is done. Waiting does not help, and a blocked outbox entry for every sentence of a history
   * would hide the ones which matter.
   */
  @Override
  public void addHistoryEntry(
      final HistoryEntryEvent event) {

    final var what = "an entry of the history of %s".formatted(event.describedSubject());
    try {
      final var message = HistoryEntryRestMapper.map(event);
      final var answer = event.userTaskId() != null
          ? api.userTaskHistoryEntryAddedEventWithHttpInfo(event.userTaskId(), message)
          : api.workflowHistoryEntryAddedEventWithHttpInfo(event.workflowId(), message);
      if (isAPage(answer)) {
        droppedByAnOlderServer(what, event, "a page of its user interface");
      } else {
        accepted();
      }
    } catch (final ApiException e) {
      if (!THE_PATH_IS_UNKNOWN.contains(e.getCode())) {
        throw failureOf(what, e);
      }
      droppedByAnOlderServer(what, event, String.valueOf(e.getCode()));
    }

  }

  /** The cockpit answers a report it took without a body, so a page comes from something else. */
  private static boolean isAPage(
      final ApiResponse<Void> answer) {

    return answer
        .getHeaders()
        .entrySet()
        .stream()
        .filter(header -> "Content-Type".equalsIgnoreCase(header.getKey()))
        .flatMap(header -> header.getValue().stream())
        .anyMatch(type -> type.startsWith("text/html"));

  }

  private void droppedByAnOlderServer(
      final String what,
      final HistoryEntryEvent event,
      final String answer) {

    logger
        .warn(
            """
                Dropping {} which workflow module '{}' added: {} answered with {}, so it does not \
                know this report. The history needs a Business Cockpit of version 1.1 or newer. \
                Update the server, or stop calling 'addToWorkflowHistory' and \
                'addToUserTaskHistory' until then. Everything else is reported as before.""",
            what, event.workflowModuleId(), describe(), answer);
    DebugTrail.step(CockpitStep.REPORT_DROPPED, "the cockpit does not know this kind of report: {}", answer);

  }

  @Override
  public void registerWorkflowModule(
      final RegisterWorkflowModuleEvent event) {

    send(
        "workflow module '%s'".formatted(event.workflowModuleId()),
        () -> api
            .registerWorkflowModule(
                event.workflowModuleId(), WorkflowModuleRestMapper.map(event)));

  }

  /**
   * Runs one call and turns what the server answered into what the outbox is to do about it.
   *
   * @param what The report being sent, for the message of a failure
   * @param call The call
   */
  private void send(
      final String what,
      final Call call) {

    try {
      call.run();
      accepted();
    } catch (final ApiException e) {
      throw failureOf(what, e);
    }

  }

  private static void accepted() {

    DebugTrail.step(CockpitStep.ACCEPTED_BY_COCKPIT, "over REST");

  }

  /** One call of the generated client, which says what went wrong by a checked exception. */
  @FunctionalInterface
  private interface Call {

    void run() throws ApiException;

  }

  /**
   * What a status the server answered with means for the entry. See decision 11 in the
   * repository's DECISIONS.md.
   *
   * @param what The report being sent
   * @param failure What the client threw
   * @return The exception ending this dispatch
   */
  private RuntimeException failureOf(
      final String what,
      final ApiException failure) {

    final var status = failure.getCode();
    if (status == NO_ANSWER) {
      DebugTrail
          .step(
              CockpitStep.COCKPIT_NOT_REACHED, "over REST: {}", (failure.getCause() == null
                  ? failure
                  : failure.getCause()).getClass().getName());
      return new IllegalStateException(
          """
              Reporting %s to %s got no answer: %s. The report is sent again."""
              .formatted(what, describe(), failure.getMessage()), failure);
    }
    if ((status == SERVICE_UNAVAILABLE) || (status == TOO_MANY_REQUESTS)) {
      DebugTrail.step(CockpitStep.COCKPIT_NOT_READY, "over REST with status {}", status);
      return new PhaseTwoRetryLater(
          """
              Reporting %s to %s was answered with %d, so the server is not taking reports right \
              now. The report waits and is sent again."""
              .formatted(what, describe(), status), retryAfterOf(failure.getResponseHeaders()));
    }
    final var blamesTheClient = (status >= FIRST_CLIENT_ERROR) && (status < FIRST_SERVER_ERROR) && (status != REQUEST_TIMEOUT);
    // 501 is a status of the server, but it says that the server does not handle this kind of
    // report at all. It answers the same way the next time, so repeating the report cannot help
    if (blamesTheClient || (status == NOT_IMPLEMENTED)) {
      DebugTrail.step(CockpitStep.REFUSED_BY_COCKPIT, "over REST with status {}", status);
      return new PhaseTwoPermanentFailure(
          """
              Reporting %s to %s was refused with %d, and sending the same report again would be \
              refused again. %s
              %s"""
              .formatted(what, describe(), status, reasonOf(failure), whatToCheckFor(status)), failure);
    }
    DebugTrail.step(CockpitStep.COCKPIT_NOT_READY, "over REST with status {}", status);
    return new IllegalStateException(
        """
            Reporting %s to %s was answered with %d. The report is sent again. %s"""
            .formatted(what, describe(), status, reasonOf(failure)), failure);

  }

  /**
   * @param failure What the client threw
   * @return What the server wrote into the body of its answer, shortened to one line, or a
   *         sentence saying that it wrote nothing
   */
  private static String reasonOf(
      final ApiException failure) {

    final var body = failure.getResponseBody();
    if ((body == null) || body.isBlank()) {
      return "The server gave no reason.";
    }
    // the server writes the body, so it can be a whole error page. One line of it is enough to
    // see what it is about, and the log stays readable
    final var oneLine = body.strip().replaceAll("\\s+", " ");
    return "The server said: \"%s\"."
        .formatted(
            oneLine.length() <= MAXIMUM_REASON_LENGTH
                ? oneLine
                : oneLine.substring(0, MAXIMUM_REASON_LENGTH)
                    + "...");

  }

  /**
   * The causes of a refusal, in the order they are worth checking. Each one says where to see
   * whether it is the one, so the developer does not have to guess.
   *
   * @param status What the server answered with
   * @return The steps, one per line
   */
  private static String whatToCheckFor(
      final int status) {

    final var versions = """
        The workflow module and the cockpit server speak different versions of the BPMS API. \
        This workflow module speaks version 1.1, under '%s'. Use a cockpit server of the same \
        release as this extension, or a newer one.""".formatted(BpmsApiPath.PATH);
    return switch (status) {
      case UNAUTHORIZED -> stepsOf(
          """
              The server does not know the credentials. Check the ones in '%s' or, for a token, \
              in '%s'. They have to be the ones the server's BPMS API is configured with."""
              .formatted(
                  ConfigurationKeys.globalKey(ConfigurationKeys.REST_USERNAME),
                  ConfigurationKeys.globalKey(ConfigurationKeys.REST_OAUTH_CLIENT_ID)));
      case FORBIDDEN -> stepsOf(
          """
              The server knows the credentials, but they may not use the BPMS API. The user or \
              the client needs the role '%s' on the server."""
              .formatted(BPMS_API_ROLE));
      case BAD_REQUEST -> stepsOf(
          versions,
          """
              The server could not read the report: a value has the wrong type, or the server \
              does not know it, like a new value of a list of choices. The server's log then has \
              the warning 'Returning HTTP 400 Bad Request' with the field it could not read.""",
          """
              The path and the body of the report name different user tasks or workflows. The \
              server's log then has the warning 'Refusing a report about ...' with both ids. \
              This extension puts the same id in both places, so the id was changed on its way \
              to the server, for example by a proxy which rewrites the path.""",
          """
              A required field of the report is missing, or a field breaks a rule of the \
              schema. The server names the field in its answer, and its log has the warning \
              'Returning HTTP 400 Bad Request: The request is not valid: ...'.""");
      case NOT_IMPLEMENTED -> stepsOf(
          versions,
          """
              Something other than the cockpit server answered, for example a proxy which does not \
              pass the request on. Check that '%s' points at the cockpit server, and look in the \
              server's log whether the report arrived there at all."""
              .formatted(ConfigurationKeys.globalKey(ConfigurationKeys.REST_BASE_URL)));
      default -> stepsOf(versions);
    };

  }

  /**
   * @param causes The possible causes, the likeliest first
   * @return The causes as numbered steps, each on its own line
   */
  private static String stepsOf(
      final String... causes) {

    final var steps = new StringBuilder(
        causes.length == 1
            ? "Check this:"
            : "Check these, one after the other:");
    for (var i = 0; i < causes.length; i++) {
      steps.append("\n%d. %s".formatted(i + 1, causes[i]));
    }
    return steps.toString();

  }

  /**
   * @param headers What the server answered with
   * @return How long the server asked to wait, or <code>null</code> where it did not say and
   *         the outbox store's own backoff decides
   */
  private static Duration retryAfterOf(
      final HttpHeaders headers) {

    final var header = headers == null ? null : headers.firstValue(RETRY_AFTER_HEADER).orElse(null);
    if ((header == null) || header.isBlank()) {
      return null;
    }
    final var value = header.trim();
    try {
      return Duration.ofSeconds(Long.parseLong(value));
    } catch (final NumberFormatException e) {
      // the other spelling of the header: the moment the server expects to be back
    }
    try {
      return positive(
          Duration
              .between(
                  OffsetDateTime.now(),
                  OffsetDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)));
    } catch (final RuntimeException e) {
      return null;
    }

  }

  /**
   * @param waiting How long the server asked to wait
   * @return The same, or <code>null</code> where the moment it named has passed already and the
   *         store's own backoff is the better answer
   */
  private static Duration positive(
      final Duration waiting) {

    return (waiting == null) || waiting.isNegative() || waiting.isZero() ? null : waiting;

  }

}
