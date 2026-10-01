package gov.nist.eee.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import gov.nist.eee.web.E3Error;
import gov.nist.eee.web.E3ErrorType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.stream.StreamSupport;

@Configuration
@PropertySource("classpath:oauth2.properties")
public class SecurityConfig {
    private static final String API_PATTERN = "/api/**";
    private static final String AUTHORIZATION_URL_PREFIX = "/oauth2/authorization/";

    /**
     * Matcher for the API surface, built the same way {@code requestMatchers(String...)} builds it so that this
     * class and the authorization rules cannot drift apart.
     */
    private static final RequestMatcher API_MATCHER = PathPatternRequestMatcher.withDefaults()
            .matcher(API_PATTERN);

    private final ObjectMapper mapper;

    private final String oauth2AuthorizationUrl;

    public SecurityConfig(ObjectMapper mapper, ClientRegistrationRepository registrations) {
        this.mapper = mapper;
        this.oauth2AuthorizationUrl = AUTHORIZATION_URL_PREFIX + singleRegistrationId(registrations);
    }

    /**
     * Resolves the registration id of the one OAuth2 client this application authenticates against.
     *
     * <p>Hardcoding the id would tie the entry point to the provider name. More than one registration means the entry
     * point would have to know which provider a given request belongs to, which is a product decision this class cannot
     * make, so it refuses at startup instead of guessing.
     *
     * <p>{@link ClientRegistrationRepository} exposes no lookup-all method; iteration is only declared by the in-memory
     * implementation, so it is discovered the same way Spring Security discovers it internally.
     *
     * @param registrations the registrations configured for this application.
     * @return the id of the sole configured registration.
     */
    private static String singleRegistrationId(ClientRegistrationRepository registrations) {
        if (!(registrations instanceof Iterable<?> iterable))
            throw new IllegalStateException("Cannot enumerate OAuth2 client registrations of type "
                    + registrations.getClass().getName());
        var ids = StreamSupport.stream(iterable.spliterator(), false)
                .map(registration -> ((ClientRegistration) registration).getRegistrationId())
                .sorted()
                .toList();
        if (ids.size() != 1)
            throw new IllegalStateException("Expected exactly one OAuth2 client registration, found " + ids);
        return ids.get(0);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return http
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth
                        // public endpoints
                        .requestMatchers("/", "/documentation/", "/manual/", "/api/**", "/error").permitAll()
                        // OAuth2 endpoints. The authorization redirect and the callback have to be reachable
                        // before the user has a session, which is exactly the state the entry point creates them in.
                        .requestMatchers("/oauth2/**", "/login/oauth2/code/**").permitAll()
                        // static resources
                        .requestMatchers("/css/**", "/js/**", "/img/**", "/uswds-2.13.2/**").permitAll()
                        // default authenticated
                        .anyRequest().authenticated()
                )
                // The API is not a browser surface. Any authentication or authorization failure on an API
                // request must be reported as a status code, never as a redirect to the login page. Every other
                // surface is a browser surface and must land on the OAuth2 provider.
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(apiEntryPoint())
                        .accessDeniedHandler(apiAccessDeniedHandler())
                )
                .oauth2Login(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .logout((logout) -> logout.logoutSuccessUrl("/").logoutUrl("/logout"))
                .addFilterBefore(new NonceFilter(), HeaderWriterFilter.class)
                .headers((headers) -> headers
                        .xssProtection(Customizer.withDefaults())
                        .contentSecurityPolicy((csp) -> csp.policyDirectives(
                                "script-src-elem 'self' cdn.jsdelivr.net accounts.google.com 'nonce-{nonce}'"
                        ))
                )
                .build();
    }

    /**
     * Entry point that returns a 401 JSON body for API requests and redirects every other request to the OAuth2
     * provider.
     *
     * <p>Setting an entry point on the chain replaces the one {@code oauth2Login} installs by default, so the browser
     * case has to be wired up explicitly here. Sending browser traffic anywhere other than the provider's
     * authorization endpoint dead ends: the target has to be reachable anonymously, and any authenticated-only page
     * re-triggers this entry point, which the browser reports as a redirect loop.
     *
     * @return the entry point for the whole filter chain.
     */
    private AuthenticationEntryPoint apiEntryPoint() {
        var entryPoints = new LinkedHashMap<RequestMatcher, AuthenticationEntryPoint>();
        entryPoints.put(API_MATCHER,
                (request, response, exception) -> writeError(response, HttpStatus.UNAUTHORIZED,
                        E3ErrorType.UNAUTHORIZED_ERROR,
                        "Authentication is required to access this resource"));
        var entryPoint = new DelegatingAuthenticationEntryPoint(entryPoints);
        entryPoint.setDefaultEntryPoint(new LoginUrlAuthenticationEntryPoint(oauth2AuthorizationUrl));
        return entryPoint;
    }

    /**
     * Access denied handler that returns a 403 JSON body for API requests and defers to the default handler for every
     * other request.
     */
    private AccessDeniedHandler apiAccessDeniedHandler() {
        var defaultHandler = new AccessDeniedHandlerImpl();
        return (request, response, exception) -> {
            if (API_MATCHER.matches(request)) {
                writeError(response, HttpStatus.FORBIDDEN, E3ErrorType.FORBIDDEN_ERROR,
                        "Access is denied for this resource");
                return;
            }
            defaultHandler.handle(request, response, exception);
        };
    }

    private void writeError(HttpServletResponse response, HttpStatus status, E3ErrorType type, String message)
            throws IOException {
        if (response.isCommitted()) return;
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getWriter(), new E3Error(type, LocalDateTime.now(), status, message));
    }
}
