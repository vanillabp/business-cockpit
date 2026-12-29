package io.vanillabp.cockpit.gui.api.v1;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Asks every list of one kind which entities it may show a user. An update stream starts with these
 * views. It learns the view of a list from its answers as well, but only if the instance which
 * holds the stream gives them.
 *
 * <p>The lists are asked while the stream opens, so within the request of the stream and not within
 * one of theirs. A list which reads something of its own from the request does not find it there.
 * If it fails, it is left out with a warning, and the stream still opens. If it answers with
 * another view than for its own request, that is no leak: whoever leaves the value out of a request
 * to the list gets the same view.
 *
 * @param <L> The kind of list
 */
public final class ViewsOfTheLists<L> {

  private static final Logger logger = LoggerFactory.getLogger(ViewsOfTheLists.class);

  /** The lists which failed before, so the log names each one once and not for every tab. */
  private final Set<String> listsWhichFailed = ConcurrentHashMap.newKeySet();

  private final ObjectProvider<L> lists;

  /**
   * Creates the question.
   *
   * @param lists The lists. They are looked up when a stream opens, because the lists need the
   *        update streams themselves
   */
  public ViewsOfTheLists(
      final ObjectProvider<L> lists) {

    this.lists = lists;

  }

  /**
   * The views a stream starts with.
   *
   * @param widestView The view every stream has, whatever lists there are
   * @param viewOfAList Asks one list
   * @return The views, each one once
   */
  public Collection<Object> startingWith(
      final Object widestView,
      final Function<L, Object> viewOfAList) {

    final var views = new LinkedHashSet<Object>();
    views.add(widestView);
    lists.forEach(list -> {
      try {
        final var view = viewOfAList.apply(list);
        if (view != null) {
          views.add(view);
        }
      } catch (RuntimeException e) {
        if (listsWhichFailed.add(list.getClass().getName())) {
          logger.warn("""
              The list '{}' could not say what it may show when an update stream opened. If another \
              instance of the cockpit answers this list, its browser misses changes the default \
              view does not show. Let 'userTasksVisibleTo' or 'workflowsVisibleTo' answer from the \
              user alone, without a value of the request. This is logged once for each list.""",
              list.getClass().getName(), e);
        }
      }
    });
    return views;

  }

}
