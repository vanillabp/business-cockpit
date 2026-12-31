package io.vanillabp.derived.cockpit;

import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.appInfoRequestMatcher;
import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.assetsRequestMatcher;
import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.currentUserRequestMatcher;
import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.staticRequestMatcher;
import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.updatesRequestMatcher;
import static io.vanillabp.cockpit.config.web.WebSecurityConfiguration.workflowModulesProxyRequestMatcher;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.RequestMatcherDelegatingAccessDeniedHandler;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.testcontainers.mongodb.MongoDBContainer;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.gui.api.v1.CloseUpdateStreamsAtLogout;
import io.vanillabp.cockpit.support.security.jwt.JwtAuthenticationToken;
import io.vanillabp.cockpit.support.security.jwt.JwtLogoutSuccessHandler;
import io.vanillabp.cockpit.support.security.jwt.JwtMapper;
import io.vanillabp.cockpit.support.security.jwt.JwtRenewalFilter;
import io.vanillabp.cockpit.support.security.jwt.JwtSecurityContextRepository;
import io.vanillabp.cockpit.support.security.jwt.PassiveJwtSecurityFilter;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A person logs in with a form of the cockpit, calls the GUI API and logs out again. The skill
 * which generates a cockpit offers this login as one of its answers, and this test proves that the
 * library supports it.
 * <p>
 * The delivered application of this module has no form login, only the login at an OpenID Connect
 * provider and HTTP basic. So the test uses {@link DerivedCockpitApplication}, an application
 * built on the library the way the wiki describes one, and gives it the chain of
 * {@link LoginWithAForm} in place of its own. The chain is the one the skill generates: Spring
 * Security's {@code formLogin}, with a post processor which writes the login into the cookie of
 * the cockpit. The form carries a token, so the chain takes a login only from the form itself.
 * <p>
 * The test walks the requests one by one, the way a browser does, with a cookie store of its own.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class ALoginWithAFormTest {

  private static final String COOKIE_OF_THE_COCKPIT = "bc";

  private static final String A_CALL_OF_THE_GUI_API = "/gui/api/v1/workflow-module";

  private static final Pattern TOKEN_IN_THE_FORM = Pattern.compile("name=\"_csrf\"[^>]* value=\"([^\"]+)\"");

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB).withReplicaSet();

  private static ConfigurableApplicationContext cockpit;

  private static int port;

  private final CookieManager cookies = new CookieManager();

  private final HttpClient browser = HttpClient
      .newBuilder()
      .cookieHandler(cookies)
      .followRedirects(HttpClient.Redirect.NEVER)
      .connectTimeout(Duration.ofSeconds(10))
      .build();

  /**
   * The chain of the GUI API and the user interface, with a login form. The users and their
   * passwords come from the user directory of the application.
   * <p>
   * The class has no {@code @Configuration}, so the component scan of
   * {@link DerivedCockpitApplication} does not find it in the other tests of this package. It
   * becomes part of the application only where this test adds it as a source.
   */
  static class LoginWithAForm {

    @Bean
    @Order(99)
    public SecurityFilterChain guiHttpSecurity(
        final HttpSecurity http,
        final ApplicationProperties properties,
        final JwtSecurityContextRepository jwtSecurityContextRepository,
        final JwtMapper<? extends JwtAuthenticationToken> jwtMapper,
        final CloseUpdateStreamsAtLogout closeUpdateStreamsAtLogout,
        final UserDirectoryService users) throws Exception {

      final var persons = new InMemoryUserDetailsManager(users
          .getAllUsers()
          .stream()
          .map(user -> User.builder()
              .username(user.getId())
              .password("{noop}"
                  + DerivedCockpitApplication.PASSWORD)
              .authorities(user.getAuthorities().stream().map(SimpleGrantedAuthority::new).toList())
              .build())
          .toList());

      final var logoutSuccess = new JwtLogoutSuccessHandler(properties.getJwt());
      logoutSuccess.setDefaultTargetUrl("/");

      // The only request which needs a token against CSRF (another site makes the browser send a
      // request). Every other request which changes something needs the cookie of the cockpit, and
      // its SameSite attribute keeps the browser from sending it along
      final var submitOfTheForm = pathPattern(HttpMethod.POST, "/login");
      // a login in another tab makes an open form too old. The start page opens the cockpit if
      // somebody is logged in, and a new form if not
      final AccessDeniedHandler backToTheStartPage = (
          request,
          response,
          refused) -> response.sendRedirect(request.getContextPath()
              + "/");

      return http
          .csrf(csrf -> csrf
              // in a cookie, because the HTTP session lives in one instance and the login may end at
              // another one
              .csrfTokenRepository(new CookieCsrfTokenRepository())
              .requireCsrfProtectionMatcher(submitOfTheForm))
          .cors(AbstractHttpConfigurer::disable)
          .anonymous(AbstractHttpConfigurer::disable)
          .authorizeHttpRequests(requests -> requests
              .requestMatchers(appInfoRequestMatcher, currentUserRequestMatcher, assetsRequestMatcher,
                  staticRequestMatcher)
              .permitAll()
              .requestMatchers(pathPattern("/actuator/**"))
              .denyAll()
              .anyRequest()
              .authenticated())
          .authenticationManager(new ProviderManager(new DaoAuthenticationProvider(persons)))
          // the GUI API answers 401 instead of a redirect to the form, so a user interface
          // notices a lost login. It comes before formLogin, so it is asked first
          .exceptionHandling(exceptions -> exceptions
              .defaultAuthenticationEntryPointFor(
                  new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                  new OrRequestMatcher(pathPattern("/gui/api/**"), workflowModulesProxyRequestMatcher))
              // defaultAccessDeniedHandlerFor(..) would do this for every request, because a single
              // handler of that kind is taken without asking its matcher
              .accessDeniedHandler(new RequestMatcherDelegatingAccessDeniedHandler(
                  new LinkedHashMap<>(Map.of(submitOfTheForm, backToTheStartPage)), new AccessDeniedHandlerImpl())))
          // formLogin(login -> login.securityContextRepository(..)) would be replaced by the
          // repository of the whole chain, which keeps the login in the HTTP session. A post
          // processor runs after that replacement
          .formLogin(login -> login
              .withObjectPostProcessor(new ObjectPostProcessor<UsernamePasswordAuthenticationFilter>() {
                @Override
                public <O extends UsernamePasswordAuthenticationFilter> O postProcess(
                    final O filter) {
                  filter.setSecurityContextRepository(jwtSecurityContextRepository);
                  return filter;
                }
              }))
          .logout(logout -> logout
              // logoutUrl(..) takes only a POST once the chain has CSRF protection, and the menu of a
              // user interface links to the logout
              .logoutRequestMatcher(pathPattern("/logout"))
              .addLogoutHandler(closeUpdateStreamsAtLogout)
              .logoutSuccessHandler(logoutSuccess))
          .addFilterAfter(new PassiveJwtSecurityFilter(properties.getJwt(), jwtMapper),
              UsernamePasswordAuthenticationFilter.class)
          .addFilterAfter(new JwtRenewalFilter(properties.getJwt(), jwtMapper, updatesRequestMatcher),
              PassiveJwtSecurityFilter.class)
          .build();

    }

  }

  @BeforeAll
  static void startTheCockpit() {

    MONGODB.start();
    cockpit = new SpringApplicationBuilder(DerivedCockpitApplication.class, LoginWithAForm.class)
        .run(
            // switches off the chains of the application, so the one above takes their place
            "--derived-cockpit.chains=false",
            "--server.port=0",
            "--spring.main.banner-mode=off",
            "--spring.mongodb.uri="
                + MONGODB.getReplicaSetUrl("form-login"),
            "--business-cockpit.title-short=Derived",
            "--business-cockpit.title-long=A cockpit with a login form",
            "--business-cockpit.application-version=1.2.3",
            "--business-cockpit.application-uri=http://localhost",
            "--business-cockpit.jwt.hmacSHA256-base64="
                + Base64.getEncoder().encodeToString(new byte[32]),
            "--bpms-api.realm-name=BPMS-API",
            "--bpms-api.username=reporting",
            "--bpms-api.password={noop}secret");
    port = ((WebServerApplicationContext) cockpit).getWebServer().getPort();

  }

  @AfterAll
  static void stopTheCockpit() {

    if (cockpit != null) {
      cockpit.close();
    }
    MONGODB.stop();

  }

  @Test
  void aPersonLogsInWithTheFormCallsTheGuiApiAndLogsOut() throws Exception {

    // without a login, the GUI API answers 401 and does not send the browser to the form
    final var withoutALogin = callTheGuiApi();
    assertThat(withoutALogin.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(withoutALogin.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();

    final var login = submitTheForm(DerivedCockpitApplication.USER, DerivedCockpitApplication.PASSWORD);
    assertThat(login.statusCode()).isEqualTo(HttpStatus.FOUND.value());
    assertThat(login.headers().firstValue(HttpHeaders.LOCATION)).hasValueSatisfying(
        location -> assertThat(location).doesNotContain("error"));
    // the login lives in the cookie of the cockpit, which a workflow module behind the proxy
    // reads as well, and not only in the HTTP session
    assertThat(cookies.getCookieStore().getCookies())
        .anyMatch(cookie -> cookie.getName().equals(COOKIE_OF_THE_COCKPIT));

    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.OK.value());
    assertThat(readTheTaskListWithAPost().statusCode()).isEqualTo(HttpStatus.OK.value());

    // the menu logs out with a plain link
    final var logout = open("/logout");
    assertThat(logout.statusCode()).isEqualTo(HttpStatus.FOUND.value());
    assertThat(cookies.getCookieStore().getCookies())
        .noneMatch(cookie -> cookie.getName().equals(COOKIE_OF_THE_COCKPIT));

    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());

  }

  /**
   * The login needs no cookie, so {@code SameSite} says nothing about it. Another site could send the
   * name and the password of an account of its own, and the person would work in that account
   * without noticing. The token stops this, because only the form of the cockpit has it.
   */
  @Test
  void aLoginWhichDoesNotComeFromTheFormIsRefused() throws Exception {

    final var login = send(DerivedCockpitApplication.USER, DerivedCockpitApplication.PASSWORD, null);
    assertThat(cookies.getCookieStore().getCookies())
        .noneMatch(cookie -> cookie.getName().equals(COOKIE_OF_THE_COCKPIT));
    assertThatTheBrowserIsSentToTheStartPage(login);

    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());

  }

  /**
   * Two tabs show the form. The login in the first one makes the form in the second one too old. The
   * second tab then opens the cockpit instead of an error page.
   */
  @Test
  void aFormLeftOpenInAnotherTabLeadsToTheCockpit() throws Exception {

    final var tokenOfTheOtherTab = tokenOfTheForm();
    submitTheForm(DerivedCockpitApplication.USER, DerivedCockpitApplication.PASSWORD);

    final var login = send(DerivedCockpitApplication.OTHER_USER, DerivedCockpitApplication.PASSWORD,
        tokenOfTheOtherTab);
    assertThatTheBrowserIsSentToTheStartPage(login);

    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.OK.value());

  }

  /**
   * A wrong password sends the browser back to the form, and hands out no cookie.
   */
  @Test
  void aWrongPasswordLogsNobodyIn() throws Exception {

    final var login = submitTheForm(DerivedCockpitApplication.USER, "wrong");
    assertThat(login.statusCode()).isEqualTo(HttpStatus.FOUND.value());
    assertThat(login.headers().firstValue(HttpHeaders.LOCATION)).hasValueSatisfying(
        location -> assertThat(location).contains("/login?error"));
    assertThat(cookies.getCookieStore().getCookies())
        .noneMatch(cookie -> cookie.getName().equals(COOKIE_OF_THE_COCKPIT));

    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());

    // the form comes back, and the next try works
    submitTheForm(DerivedCockpitApplication.USER, DerivedCockpitApplication.PASSWORD);
    assertThat(callTheGuiApi().statusCode()).isEqualTo(HttpStatus.OK.value());

  }

  private static void assertThatTheBrowserIsSentToTheStartPage(
      final HttpResponse<String> answer) {

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.FOUND.value());
    assertThat(answer.headers().firstValue(HttpHeaders.LOCATION)).hasValueSatisfying(
        location -> assertThat(URI.create(location).getPath()).isEqualTo("/"));

  }

  /**
   * Opens the form and sends it. The HTTP session is dropped in between, as if another instance of
   * the cockpit took the login.
   */
  private HttpResponse<String> submitTheForm(
      final String username,
      final String password) throws IOException, InterruptedException {

    final var token = tokenOfTheForm();
    List
        .copyOf(cookies.getCookieStore().getCookies())
        .stream()
        .filter(cookie -> cookie.getName().equals("JSESSIONID"))
        .forEach(cookie -> cookies.getCookieStore().remove(null, cookie));
    return send(username, password, token);

  }

  private String tokenOfTheForm() throws IOException, InterruptedException {

    final var token = TOKEN_IN_THE_FORM.matcher(open("/login").body());
    assertThat(token.find()).as("the form has a token").isTrue();
    return token.group(1);

  }

  private HttpResponse<String> send(
      final String username,
      final String password,
      final String token) throws IOException, InterruptedException {

    final var form = "username="
        + URLEncoder.encode(username, StandardCharsets.UTF_8)
        + "&password="
        + URLEncoder.encode(password, StandardCharsets.UTF_8)
        + (token == null
            ? ""
            : "&_csrf="
                + URLEncoder.encode(token, StandardCharsets.UTF_8));
    return browser.send(HttpRequest
        .newBuilder(cockpitUri("/login"))
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
        .POST(HttpRequest.BodyPublishers.ofString(form))
        .build(), HttpResponse.BodyHandlers.ofString());

  }

  private HttpResponse<String> open(
      final String path) throws IOException, InterruptedException {

    return browser.send(HttpRequest
        .newBuilder(cockpitUri(path))
        .header(HttpHeaders.ACCEPT, MediaType.TEXT_HTML_VALUE)
        .GET()
        .build(), HttpResponse.BodyHandlers.ofString());

  }

  private HttpResponse<String> readTheTaskListWithAPost() throws IOException, InterruptedException {

    return browser.send(HttpRequest
        .newBuilder(cockpitUri("/gui/api/v1/usertask"))
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        .POST(HttpRequest.BodyPublishers.ofString("{ \"pageNumber\": 0, \"pageSize\": 10 }"))
        .build(), HttpResponse.BodyHandlers.ofString());

  }

  private HttpResponse<String> callTheGuiApi() throws IOException, InterruptedException {

    return browser.send(HttpRequest
        .newBuilder(cockpitUri(A_CALL_OF_THE_GUI_API))
        .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
        .GET()
        .build(), HttpResponse.BodyHandlers.ofString());

  }

  private static URI cockpitUri(
      final String path) {

    return URI.create("http://localhost:"
        + port
        + path);

  }

}
