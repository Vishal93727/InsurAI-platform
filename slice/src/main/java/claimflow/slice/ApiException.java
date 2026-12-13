package claimflow.slice;

/** A problem the caller can understand and fix: an HTTP status, a stable code and a plain-language message. */
final class ApiException extends RuntimeException {

    final int status;
    final String code;

    ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }

    static ApiException unauthorized(String message) {
        return new ApiException(401, "unauthenticated", message);
    }

    static ApiException forbidden(String message) {
        return new ApiException(403, "forbidden", message);
    }

    static ApiException notFound(String what) {
        return new ApiException(404, "not-found", what + " not found");
    }

    static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }

    static ApiException unprocessable(String code, String message) {
        return new ApiException(422, code, message);
    }
}
