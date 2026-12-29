package app.drop.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;

/** A service that is down or too slow gives a clear 503 instead of a 500. */
@RestControllerAdvice
class ServiceDownHandler {

    private static final Logger log = LoggerFactory.getLogger(ServiceDownHandler.class);

    @ExceptionHandler({ResourceAccessException.class, IOException.class})
    ProblemDetail serviceDown(Exception e) {
        log.warn("A service did not answer: {}", e.toString());
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "This part of the app is not answering. Please try again in a moment.");
        problem.setProperty("code", "SERVICE_UNAVAILABLE");
        return problem;
    }
}
