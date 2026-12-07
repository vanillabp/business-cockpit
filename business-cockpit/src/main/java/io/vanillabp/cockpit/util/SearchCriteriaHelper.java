package io.vanillabp.cockpit.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;

import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.util.StringUtils;

/**
 * Turns the filters of a list request into MongoDB criteria.
 */
public class SearchCriteriaHelper {

  /**
   * The field of the full text, which a filter without a path searches together with the note.
   */
  private static final String FULL_TEXT = "detailsFulltextSearch";

  /**
   * Groups the filters without a path. No real path is empty, so a filter with the path
   * {@value #FULL_TEXT} stays in a group of its own.
   */
  private static final String NO_PATH = "";

  /**
   * Only static methods, so nobody needs an instance.
   */
  private SearchCriteriaHelper() {

  }

  /**
   * Creates one criterion per path. The query of a filter is plain text: a field matches if it
   * contains the text. A filter without a path searches the full text and the note.
   * <p>
   * Filters on the same path are joined with OR, and so are the filters without a path. The
   * criteria of different paths are meant to be joined with AND, together with the rest of the
   * query. So a caller puts them into one {@code andOperator}, and never adds them to a query one
   * by one: a query of Spring Data refuses a second criterion with the same key.
   *
   * @param searchQueries The filters, or {@code null}
   * @return One criterion per path, in the order the paths first turn up. An empty list if there
   *         are no filters.
   */
  public static List<Criteria> buildSearchCriteria(
      final Collection<SearchQuery> searchQueries) {

    if ((searchQueries == null) || searchQueries.isEmpty()) {
      return List.of();
    }

    final var filtersByPath = new LinkedHashMap<String, List<Criteria>>();
    searchQueries.forEach(query -> filtersByPath
        .computeIfAbsent(StringUtils.hasText(query.path()) ? query.path() : NO_PATH, path -> new ArrayList<>())
        .add(criterionOf(query)));

    return filtersByPath
        .values()
        .stream()
        .map(filtersOfOnePath -> filtersOfOnePath.size() == 1
            ? filtersOfOnePath.getFirst()
            : new Criteria().orOperator(filtersOfOnePath))
        .toList();

  }

  /**
   * The conditions of a list together with its filters, see {@link #buildSearchCriteria(Collection)}.
   *
   * @param conditions The conditions of the list, which do not depend on the filters, or
   *        {@code null}
   * @param searchQueries The filters, or {@code null}
   * @return All of them in one list, for one {@code andOperator}
   */
  public static List<Criteria> withFilters(
      final List<Criteria> conditions,
      final Collection<SearchQuery> searchQueries) {

    final var result = new ArrayList<Criteria>();
    if (conditions != null) {
      result.addAll(conditions);
    }
    result.addAll(buildSearchCriteria(searchQueries));
    return result;

  }

  /**
   * The condition of a list which shows the entries of some workflow modules only. It is a filter
   * like the others: it narrows what the visibility of the list lets through and never widens it.
   *
   * @param workflowModuleIds The ids of the workflow modules, or {@code null}
   * @return One criterion, or an empty list for {@code null} or no ids. No ids means every workflow
   *         module, so a request which does not send the limit gets the list it always got.
   */
  public static List<Criteria> onlyTheWorkflowModules(
      final Collection<String> workflowModuleIds) {

    if ((workflowModuleIds == null) || workflowModuleIds.isEmpty()) {
      return List.of();
    }
    return List.of(Criteria.where("workflowModuleId").in(workflowModuleIds));

  }

  /**
   * A filter with a path matches that path. A filter without one searches the full text: the
   * words the workflow module reported, and the note the users keep about the entry.
   */
  private static Criteria criterionOf(
      final SearchQuery query) {

    final var options = query.caseInsensitive() ? "i" : "";
    if (StringUtils.hasText(query.path())) {
      return Criteria.where(query.path()).regex(literally(query.query()), options);
    }
    return new Criteria().orOperator(
        Criteria.where(FULL_TEXT).regex(literally(query.query()), options),
        Criteria.where(NotesOfTheCockpit.FIELD).regex(literally(query.query()), options));

  }

  /**
   * Turns what a user typed into a regular expression which matches exactly that text. Every
   * place which puts a user's input into a regular expression for MongoDB uses this method.
   * <p>
   * Without it, a character like {@code .}, {@code (} or {@code +} would not find itself, and a
   * user could send a pattern like {@code (a+)+$} which keeps the database busy for a long time.
   * <p>
   * MongoDB runs the expression with its own engine, PCRE, not with Java's. So this method does
   * not use {@link java.util.regex.Pattern#quote(String)}. It puts a backslash in front of every
   * ASCII punctuation character. Both engines read a backslash in front of such a character as
   * "this character itself". Letters, digits, spaces and everything outside ASCII stay as they
   * are.
   *
   * @param text What the user typed, or {@code null}
   * @return A regular expression which matches the text, an empty string for {@code null}
   */
  public static String literally(
      final String text) {

    if (text == null) {
      return "";
    }
    final var result = new StringBuilder(text.length() * 2);
    text.chars().forEach(character -> {
      if (needsABackslash(character)) {
        result.append('\\');
      }
      result.append((char) character);
    });
    return result.toString();

  }

  /**
   * ASCII punctuation, which holds every character with a meaning in a regular expression.
   */
  private static boolean needsABackslash(
      final int character) {

    if ((character >= 128) || Character.isLetterOrDigit(character)) {
      return false;
    }
    return !Character.isWhitespace(character) && !Character.isISOControl(character);

  }

}
