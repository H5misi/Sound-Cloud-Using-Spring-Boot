package com.soundcloud.SoundCloudUsingSpringBoot.common.exception;

import java.util.stream.Collectors;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.soundcloud.SoundCloudUsingSpringBoot.common.response.ErrorResponse;


/**
 * Handles application exceptions globally and converts them
 * into standardized JSON error responses.
 */


// @RestControllerAdvice -> Global exception handler for REST APIs
// (ensure responses return as JSON instead of views like HTML)
//
// extends ResponseEntityExceptionHandler -> Spring's base class that already maps every
// standard Spring MVC exception (invalid @Valid body, malformed JSON, unsupported method,
// unsupported media type, ...) to its correct status code (400, 405, 415, ...).
// Spring picks the most specific matching handler, so those inherited handlers win over
// the Exception.class fallback below, which now only catches truly unexpected errors.
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
    
    //ExceptionHandler(ResourceNotFoundException.class)
    // -> if (ResourceNotFoundException) is thrown anywhere, call the method below
    @ExceptionHandler(ResourceNotFoundException.class) 
    // ResponseEntity<ErrorResponse> -> the return type of the handler
    // (ResponseEntity<T>, T represents the type of the HTTP response body.)
    public ResponseEntity<ErrorResponse> handleResourceNotFound (ResourceNotFoundException exception){
        // Creates the JSON body with: status (HttpStatus.~.value()) and the message (exception.getMessage())
        ErrorResponse response = new ErrorResponse(HttpStatus.NOT_FOUND.value(), exception.getMessage());

        /**
         * Creates and return the full HTTP response
         * 
         * example: 
         * 
            404 Not Found
            {
                "status": 404,
                "message": "User with identifier [5] was not found!"
            }
         *
         * .status(...) -> controls [ 404 Not Found ]
         * .body(...) -> controls [
         *                          {
         *                          "status":"...",
         *                           "message":"..."
         *                           }
         *                         ]
         * */ 
        
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(response);
    }


    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(BadRequestException exception){
        // 400 -> Bad Request 
        ErrorResponse response = new ErrorResponse(HttpStatus.BAD_REQUEST.value(), exception.getMessage());

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }


    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ErrorResponse> handleUnauthorized(UnauthorizedException exception){
        // 401 -> Unauthorized 
        ErrorResponse response = new ErrorResponse(HttpStatus.UNAUTHORIZED.value(), exception.getMessage());

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }


    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException exception){
        // 403 -> Forbidden (Access Denied)
        ErrorResponse response = new ErrorResponse(HttpStatus.FORBIDDEN.value(), exception.getMessage());

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(response);
    }


    /**
     * Converts every response produced by the inherited Spring MVC handlers
     * into our ErrorResponse format, so clients always get the same JSON shape.
     *
     * super.handleExceptionInternal(...) builds Spring's default response: the correct
     * headers (e.g. the "Allow" header of a 405) and a ProblemDetail body whose "detail"
     * is a safe, client-facing message (e.g. "Failed to read request").
     * We keep its headers and status and only replace the body. exception.getMessage()
     * is not used because it can expose internal details (e.g. JSON parser errors).
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {

        ResponseEntity<Object> defaultResponse =
                super.handleExceptionInternal(exception, body, headers, statusCode, request);

        // null -> the response was already committed; nothing more can be written.
        if (defaultResponse == null) {
            return null;
        }

        // defaultResponse.getBody() is Spring's default error body, typed as Object.
        // For built-in errors it's a ProblemDetail: Spring's standard error object
        // (type, title, status, detail, instance).
        // "instanceof ProblemDetail problemDetail" checks that the body really is a ProblemDetail,
        // and if so, casts it into a new variable named 'problemDetail' (Java 16+).
        // After &&, we can safely use 'problemDetail' to check that its detail message isn't null.
        String message = (defaultResponse.getBody() instanceof ProblemDetail problemDetail
                && problemDetail.getDetail() != null)
                        ? problemDetail.getDetail()
                        : "Request could not be processed";

        return ResponseEntity.status(statusCode)
                .headers(defaultResponse.getHeaders())
                .body(new ErrorResponse(statusCode.value(), message));
    }


    /**
     * Handles @Valid failures on request bodies (400) with a message listing
     * each invalid field, e.g. "size: must not be null; fileType: must not be null".
     *
     * Spring's default message ("Invalid request content.") does not tell the client
     * which field to fix. Errors are sorted because Bean Validation does not guarantee
     * their order, which keeps the message stable.
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {

        String message = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));

        // Class-level constraints produce no field errors; avoid an empty message.
        if (message.isEmpty()) {
            message = "Validation failed";
        }

        return ResponseEntity.status(status)
                .headers(headers)
                .body(new ErrorResponse(status.value(), message));
    }


    /**
     * Fallback handler for all unhandled exceptions.
     *
     * This method catches unexpected errors that are not
     * explicitly handled by other exception handlers,
     * such as:
     * - NullPointerException
     * - IllegalStateException
     * - ArithmeticException
     * - Third-party library failures
     *
     * Returns a generic HTTP 500 response to avoid exposing
     * internal application details to API consumers.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleExceptions(){
        // 500 -> Internal server error
        ErrorResponse response = new ErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR.value(), "An unexpected error occurred");

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
    }

}
