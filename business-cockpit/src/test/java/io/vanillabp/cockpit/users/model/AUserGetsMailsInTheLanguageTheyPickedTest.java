package io.vanillabp.cockpit.users.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.data.repository.core.support.RepositoryComposition.RepositoryFragments;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.mongodb.MongoDBContainer;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeReadConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeWriteConverter;
import io.vanillabp.cockpit.notification.NotificationProperties;
import io.vanillabp.cockpit.notification.NotificationType;
import io.vanillabp.cockpit.notification.email.EmailNotificationService;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.users.UserLanguage;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A user picks a language in the user interface, and the notification e-mails come in it. Measured
 * against a real MongoDB and a real mail server, because the language has to survive the way through
 * the database.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AUserGetsMailsInTheLanguageTheyPickedTest {

  private static final String MARTIN = "martin";

  private static final String PETRA = "petra";

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB);

  private static MongoClient mongoClient;

  private UserRepository users;

  private UserLanguage language;

  private GreenMail mailServer;

  @BeforeAll
  static void startMongoDb() {

    MONGODB.start();
    mongoClient = MongoClients.create(MONGODB.getConnectionString());

  }

  @AfterAll
  static void stopMongoDb() {

    if (mongoClient != null) {
      mongoClient.close();
    }
    MONGODB.stop();

  }

  @BeforeEach
  void anEmptyDatabase() {

    final var factory = new SimpleMongoClientDatabaseFactory(mongoClient, "cockpit-"
        + UUID.randomUUID());
    final var conversions = new MongoCustomConversions(List.of(
        new OffsetDateTimeReadConverter(),
        new OffsetDateTimeWriteConverter()));
    final var mappingContext = new MongoMappingContext();
    mappingContext.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
    mappingContext.afterPropertiesSet();
    final var converter = new MappingMongoConverter(new DefaultDbRefResolver(factory), mappingContext);
    converter.setCustomConversions(conversions);
    converter.afterPropertiesSet();
    final var mongoTemplate = new MongoTemplate(factory, converter);

    users = new MongoRepositoryFactory(mongoTemplate).getRepository(
        UserRepository.class,
        RepositoryFragments.just(new UserDocumentWritesImpl(mongoTemplate)));
    language = new UserLanguage(mongoTemplate);

  }

  @BeforeEach
  void aMailServer() {

    mailServer = new GreenMail(ServerSetupTest.SMTP.dynamicPort());
    mailServer.start();

  }

  @AfterEach
  void noMailServer() {

    mailServer.stop();

  }

  @Test
  void theMailAndTheTitleOfTheTaskAreInTheLanguagePicked() throws Exception {

    language.set(MARTIN, "de-AT");
    mail(MARTIN, PETRA);

    assertThat(textOfTheMailTo(MARTIN))
        .contains("Rechnung freigeben")
        .doesNotContain("Approve invoice");
    assertThat(textOfTheMailTo(PETRA))
        .as("a user without a choice gets the default language")
        .contains("Approve invoice")
        .doesNotContain("Rechnung freigeben");

  }

  @Test
  void aChoiceTakenBackMeansTheDefaultLanguageAgain() throws Exception {

    language.set(MARTIN, "de");
    language.set(MARTIN, null);
    mail(MARTIN);

    assertThat(language.get(MARTIN)).isEmpty();
    assertThat(textOfTheMailTo(MARTIN)).contains("Approve invoice");

  }

  /** The document holds a text, and Java has two spellings of a locale of which one is not readable. */
  @Test
  void aTagComesBackAsItWasPickedInItsUsualSpelling() {

    for (final var tag : Map.of("de", "de", "DE-at", "de-AT", "zh-Hant-TW", "zh-Hant-TW", "es-419", "es-419")
        .entrySet()) {
      language.set(MARTIN, tag.getKey());

      assertThat(language.get(MARTIN)).contains(tag.getValue());
      assertThat(users.findById(MARTIN).orElseThrow().getLocale())
          .isEqualTo(Locale.forLanguageTag(tag.getValue()));
    }

  }

  @Test
  void whatIsNoLanguageTagIsRefusedAndChangesNothing() {

    language.set(MARTIN, "de");

    for (final var noTag : List.of("", " ", "de_AT", "german", "d", "de-", "x-klingon", "$de")) {
      assertThatThrownBy(() -> language.set(MARTIN, noTag))
          .as("'%s'", noTag)
          .isInstanceOf(BcInvalidRequestException.class)
          .hasMessageContaining("'language' has to be a language tag like 'de' or 'de-AT'");
    }
    assertThat(language.get(MARTIN)).contains("de");

  }

  /** So a save of the whole document which read it before fails instead of wiping the choice out. */
  @Test
  void eachChangeRaisesTheVersionAndLeavesTheOtherPartsAsTheyWere() {

    users.writeRecipientConfiguration(MARTIN, "email", Map.of("emailAddress", "martin@example.com"));
    final var first = users.findById(MARTIN).orElseThrow().getVersion();

    language.set(MARTIN, "de");
    language.set(MARTIN, null);
    language.set(MARTIN, null);

    final var stored = users.findById(MARTIN).orElseThrow();
    assertThat(stored.getVersion()).as("the second null changed nothing").isEqualTo(first + 2);
    assertThat(stored.getRecipientConfigurations())
        .isEqualTo(Map.of("email", Map.of("emailAddress", "martin@example.com")));

  }

  private void mail(
      final String... userIds) {

    for (final var userId : userIds) {
      users.writeRecipientConfiguration(userId, "email", Map.of("emailAddress", addressOf(userId)));
    }
    final var mailSender = new JavaMailSenderImpl();
    mailSender.setHost("localhost");
    mailSender.setPort(mailServer.getSmtp().getPort());
    final var application = new ApplicationProperties();
    application.setApplicationUri("http://cockpit.example.org");
    application.setDefaultLocale(Locale.ENGLISH);
    final var notifications = new NotificationProperties();
    notifications.getSmtp().setFrom("cockpit@example.org");
    final var task = new UserTask();
    task.setId("task-1");
    task.setTitle(Map.of("en", "Approve invoice", "de", "Rechnung freigeben"));
    task.setNotificationType(NotificationType.CREATED);

    new EmailNotificationService(notifications, users, mailSender, application)
        .sendNotification(List.of(userIds), task);

  }

  private String textOfTheMailTo(
      final String userId) throws Exception {

    for (final var message : mailServer.getReceivedMessages()) {
      if (message.getAllRecipients()[0].toString().equals(addressOf(userId))) {
        return (String) message.getContent();
      }
    }
    throw new AssertionError("no mail to "
        + userId);

  }

  private static String addressOf(
      final String userId) {

    return userId
        + "@example.org";

  }

}
