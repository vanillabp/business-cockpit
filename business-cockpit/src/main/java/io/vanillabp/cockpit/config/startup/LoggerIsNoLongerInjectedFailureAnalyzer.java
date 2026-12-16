package io.vanillabp.cockpit.config.startup;

import org.slf4j.Logger;
import org.springframework.beans.factory.InjectionPoint;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.analyzer.AbstractInjectionFailureAnalyzer;
import org.springframework.core.Ordered;

/**
 * Explains a missing bean of type {@link Logger}. Version 1 of the cockpit had a bean which handed a
 * logger to every field or parameter of that type, and the cockpit no longer has it. Without this
 * analyzer the start ends with Spring Boot's report about a missing bean, which does not say that
 * the cockpit used to provide it, or what to write instead.
 * <p>
 * Any other missing bean is left to Spring Boot's own analyzer, because this one answers
 * {@code null} for it.
 * <p>
 * Registered in {@code META-INF/spring.factories}, which is where Spring Boot looks for failure
 * analyzers.
 */
public class LoggerIsNoLongerInjectedFailureAnalyzer extends AbstractInjectionFailureAnalyzer<NoSuchBeanDefinitionException> implements Ordered {

  /**
   * Creates the analyzer. Spring Boot creates it from {@code META-INF/spring.factories}.
   */
  public LoggerIsNoLongerInjectedFailureAnalyzer() {
  }

  /**
   * Spring Boot asks the analyzers in their order and takes the first answer. Its own analyzer of
   * a missing bean has no order, so without one here the order of the jars on the class path
   * would decide whose report the developer sees.
   */
  @Override
  public int getOrder() {
    return Ordered.HIGHEST_PRECEDENCE;
  }

  @Override
  protected FailureAnalysis analyze(
      final Throwable rootFailure,
      final NoSuchBeanDefinitionException cause,
      final String injectionPoint) {

    if (!Logger.class.equals(cause.getBeanType())) {
      return null;
    }

    final var whereItIsInjected = injectionPoint != null
        ? injectionPoint
        : "A bean of the application";
    final var className = simpleNameOfTheInjectingClass(rootFailure);

    final var description = whereItIsInjected
        + " asks for a bean of type '"
        + Logger.class.getName()
        + "', and there is none. Version 1 of the Business Cockpit had a bean which handed a logger to "
        + "every field or parameter of this type. The cockpit no longer has it.";

    final var action = """
        Let the class create its own logger instead of injecting one:

        1. Remove the field or parameter of type 'Logger' named above, and its @Autowired.
        2. Either annotate the class with Lombok's @Slf4j and use the field 'log' which Lombok adds,
           or declare the logger in the class:

               private static final Logger logger = LoggerFactory.getLogger(%s.class);

        The section "The cockpit no longer injects a `Logger`" of the Business Cockpit's \
        UPGRADE.md says more.""".formatted(className);

    return new FailureAnalysis(description, action, cause);

  }

  /**
   * The class to write into the line the developer copies. Spring knows it only when the logger was
   * asked for at a field or a parameter. The most nested injection point is the one which asked for
   * the logger: the ones around it belong to the beans which waited for that bean.
   */
  private static String simpleNameOfTheInjectingClass(
      final Throwable failure) {

    String simpleName = "MyClass";
    Throwable current = failure;
    while (current != null) {
      if (current instanceof UnsatisfiedDependencyException unsatisfied) {
        final InjectionPoint injectionPoint = unsatisfied.getInjectionPoint();
        if (injectionPoint != null) {
          simpleName = injectionPoint.getMember().getDeclaringClass().getSimpleName();
        }
      }
      current = current.getCause();
    }
    return simpleName;

  }

}
