package app.drop.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/**
 * Phones and pages ask "anything new?" every few seconds. Those traces would bury the ones that matter, so they get a
 * trace that is marked as not wanted, which every service after this one respects. The metrics still count them.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class PollsAreNotTraced extends OncePerRequestFilter {

    private static final String TRACE = "traceparent";
    private static final List<PathPattern> POLLS = Stream.of("/api/driver", "/api/driver/online", "/api/tracking/position",
                    "/api/orders/{id}", "/api/restaurants/{id}/tickets", "/api/admin/orders/stuck")
            .map(PathPatternParser.defaultInstance::parse).toList();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var path = PathContainer.parsePath(request.getRequestURI());
        var isPoll = !request.getMethod().equals("POST") && POLLS.stream().anyMatch(p -> p.matches(path));
        chain.doFilter(isPoll ? new Unwanted(request) : request, response);
    }

    private static class Unwanted extends HttpServletRequestWrapper {

        private final String trace;

        Unwanted(HttpServletRequest request) {
            super(request);
            var random = ThreadLocalRandom.current();
            trace = "00-%016x%016x-%016x-00".formatted(random.nextLong(), random.nextLong(), random.nextLong(1, Long.MAX_VALUE));
        }

        @Override
        public String getHeader(String name) {
            return name.equalsIgnoreCase(TRACE) ? trace : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return name.equalsIgnoreCase(TRACE) ? Collections.enumeration(List.of(trace)) : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            var names = Collections.list(super.getHeaderNames());
            names.removeIf(TRACE::equalsIgnoreCase);
            names.add(TRACE);
            return Collections.enumeration(names);
        }
    }
}
