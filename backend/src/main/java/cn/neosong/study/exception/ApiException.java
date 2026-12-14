package cn.neosong.study.exception;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Object details;

    public ApiException(int status, String code, String message, Object details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public int status() { return status; }
    public String code() { return code; }
    public Object details() { return details; }

    public static ApiException invalid(String message) {
        return new ApiException(400, "INVALID_INPUT", message, null);
    }

    public static ApiException validation(String message, Object details) {
        return new ApiException(400, "VALIDATION_FAILED", message, details);
    }

    public static ApiException clarification(String message) {
        return new ApiException(400, "CLARIFICATION_NEEDED", message, null);
    }

    public static ApiException notFound(String entity) {
        return new ApiException(404, "NOT_FOUND", "找不到" + entity, null);
    }

    public static ApiException state(String message) {
        return new ApiException(409, "INVALID_STATE", message, null);
    }

    public static ApiException stale() {
        return new ApiException(409, "STALE_PROPOSAL", "计划版本已变化，请重新预览", null);
    }

    public static ApiException modelError(String message) {
        return new ApiException(502, "MODEL_ERROR", message, null);
    }

    public static ApiException modelUnavailable(String message) {
        return new ApiException(503, "MODEL_UNAVAILABLE", message, null);
    }
}
