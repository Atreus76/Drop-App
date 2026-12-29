package app.drop.tracking;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** An error the caller can act on. The code is part of the API; the message is for people. */
class ApiException extends ErrorResponseException {

    ApiException(HttpStatus status, String code, String message) {
        super(status, problem(status, code, message), null);
    }

    ApiException(HttpStatus status, String code, String message, Throwable cause) {
        super(status, problem(status, code, message), cause);
    }

    private static ProblemDetail problem(HttpStatus status, String code, String message) {
        var problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setProperty("code", code);
        return problem;
    }
}
