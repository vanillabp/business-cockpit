package io.vanillabp.cockpit.users;

import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Optional;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.users.model.User;

/**
 * Reads and writes the language a user picked, in the field {@code locale} of the user's document.
 * The notification e-mails of the user are written in it.
 * <p>
 * Each write is one atomic update of this field, and it raises {@code version}, as every write of one
 * part of the user's document does (see {@code UserDocumentWrites}).
 */
@Component
public class UserLanguage {

  private static final String FIELD = "locale";

  private final MongoTemplate mongoTemplate;

  /**
   * Creates the service.
   *
   * @param mongoTemplate Used to read and write the user documents
   */
  public UserLanguage(
      final MongoTemplate mongoTemplate) {

    this.mongoTemplate = mongoTemplate;

  }

  /**
   * Reads the language of a user. Nothing else of the document is read, so a part of it which
   * cannot be read does not keep the user from signing in.
   *
   * @param userId The user
   * @return The language tag, or empty if the user picked none
   */
  public Optional<String> get(
      final String userId) {

    final var query = Query.query(Criteria.where("_id").is(userId));
    query.fields().include(FIELD);
    return Optional
        .ofNullable(mongoTemplate.findOne(query, User.class))
        .map(User::getLocale)
        .map(Locale::toLanguageTag);

  }

  /**
   * Stores the language of a user.
   *
   * @param userId The user
   * @param languageTag The language tag, or {@code null} to take the choice back
   * @throws BcInvalidRequestException If the value is no language tag
   */
  public void set(
      final String userId,
      final String languageTag) {

    if (languageTag == null) {
      // only a document which holds a language is changed, so a second try raises no version
      mongoTemplate.updateFirst(
          Query.query(Criteria.where("_id").is(userId).and(FIELD).exists(true)),
          new Update()
              .unset(FIELD)
              .inc("version", 1),
          User.class);
      return;
    }

    mongoTemplate.upsert(
        Query.query(Criteria.where("_id").is(userId)),
        new Update()
            // as a language tag, because the text Java writes for a locale with a script, like
            // zh-Hant, cannot be read back
            .set(FIELD, validated(languageTag))
            .inc("version", 1),
        User.class);

  }

  /**
   * The tag in its usual spelling, {@code de-AT} for {@code DE-at}. Java also takes the name of a
   * language, like {@code german}, because the standard keeps room for languages of up to eight
   * letters. None exists, so such a value is refused.
   * <p>
   * The dev shell simulator holds the same rule in {@code OfficialApiCurrentUserController}.
   */
  private static String validated(
      final String languageTag) {

    try {
      final var locale = new Locale.Builder().setLanguageTag(languageTag).build();
      if (locale.getLanguage().length() == 2 || locale.getLanguage().length() == 3) {
        return locale.toLanguageTag();
      }
    } catch (IllformedLocaleException e) {
      // answered below
    }
    throw new BcInvalidRequestException("'language' has to be a language tag like 'de' or 'de-AT', or null");

  }

}
