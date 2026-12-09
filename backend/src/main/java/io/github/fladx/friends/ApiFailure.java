package io.github.fladx.friends;

final class ApiFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final int status;
    final String code;

    ApiFailure(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiFailure bad(String code, String message) { return new ApiFailure(400, code, message); }
    static ApiFailure unauthenticated() {
        return new ApiFailure(401, "UNRECOGNIZED_USER", "В X-User-Id нужен ID существующего пользователя.");
    }
    static ApiFailure forbidden() {
        return new ApiFailure(403, "FORBIDDEN", "Решение может принять только получатель заявки.");
    }
    static ApiFailure missing(String code, String message) { return new ApiFailure(404, code, message); }
    static ApiFailure conflict(String code, String message) { return new ApiFailure(409, code, message); }
}
