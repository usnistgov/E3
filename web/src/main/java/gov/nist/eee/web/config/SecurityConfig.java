package gov.nist.eee.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import gov.nist.eee.web.E3Error;
import gov.nist.eee.web.E3ErrorType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.time.LocalDateTime;

@Configuration
@PropertySource("classpath:oauth2.properties")
public class SecurityConfig {
    private static final String API_PATTERN = "/api/**";
    private static final String LOGIN_URL = "/login";
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ObjectMapper mapper;

    public SecurityConfig(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return http
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth
                        // public endpoints
                        .requestMatchers("/", "/documentation/", "/manual/", "/api/**", "/error").permitAll()
                        // static resources
                        .requestMatchers("/css/**", "/js/**", "/img/**", "/uswds-2.13.2/**").permitAll()
                        // default authenticated
                        .anyRequest().authenticated()
                )
                // The API is not a browser surface. Any authentication or authorization failure on an API
                // request must be reported as a status code, never as a redirect to the login page.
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
     * Entry point that returns a 401 JSON body for API requests and keeps the default redirect to the login page for
     * every other request.
     */
    private AuthenticationEntryPoint apiEntryPoint() {
        var loginEntryPoint = new LoginUrlAuthenticationEntryPoint(LOGIN_URL);
        return (request, response, exception) -> {
            if (isApiRequest(request)) {
                writeError(response, HttpStatus.UNAUTHORIZED, E3ErrorType.UNAUTHORIZED_ERROR,
                        "Authentication is required to access this resource");
                return;
            }
            loginEntryPoint.commence(request, response, exception);
        };
    }

    /**
     * Access denied handler that returns a 403 JSON body for API requests and defers to the default handler for every
     * other request.
     */
    private AccessDeniedHandler apiAccessDeniedHandler() {
        var defaultHandler = new AccessDeniedHandlerImpl();
        return (request, response, exception) -> {
            if (isApiRequest(request)) {
                writeError(response, HttpStatus.FORBIDDEN, E3ErrorType.FORBIDDEN_ERROR,
                        "Access is denied for this resource");
                return;
            }
            defaultHandler.handle(request, response, exception);
        };
    }

    /**
     * Determines if a request targets the API, comparing only the part of the URI below the context path.
     *
     * @param request the request to check.
     * @return true if the request is for an API endpoint, false otherwise.
     */
    private static boolean isApiRequest(HttpServletRequest request) {
        var path = request.getRequestURI();
        var contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath))
            path = path.substring(contextPath.length());
        return PATH_MATCHER.match(API_PATTERN, path);
    }

    private void writeError(HttpServletResponse response, HttpStatus status, E3ErrorType type, String message)
            throws IOException {
        if (response.isCommitted()) return;
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getWriter(), new E3Error(type, LocalDateTime.now(), status, message));
    }
}
